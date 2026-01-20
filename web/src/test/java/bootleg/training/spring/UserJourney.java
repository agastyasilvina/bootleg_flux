package bootleg.training.spring;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.MethodOrderer.OrderAnnotation;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.BufferingClientHttpRequestFactory;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.DefaultResponseErrorHandler;
import org.springframework.web.client.RestTemplate;
import bootleg.training.spring.api.UC2_GetAllAuthors.GetAuthorsResponse;
import bootleg.training.spring.api.UC1_GetAllPosts.GetPostsResponse;
import bootleg.training.spring.util.WaitForApp;

import java.io.IOException;
import java.util.Arrays;
import java.util.UUID;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static bootleg.training.spring.api.UC3_GetPostDetails.GetPostDetailsResponse;
import static bootleg.training.spring.api.UC4_CreatePost.CreatePostRequest;

@SuppressWarnings("DataFlowIssue")
@TestInstance(PER_CLASS)
@SpringBootTest
@TestMethodOrder(OrderAnnotation.class)
public abstract class UserJourney {

  protected abstract String baseUrl();

  public static class Web extends UserJourney {
    protected String baseUrl() {
      return "http://localhost:8080/";
    }
  }

  public static class Flux extends UserJourney {
    protected String baseUrl() {
      return "http://localhost:8081/";
    }
  }

  public static final String NEW_COMMENT = "new text";
  // https://stackoverflow.com/questions/7952154/spring-resttemplate-how-to-enable-full-debugging-logging-of-requests-responses
  private final RestTemplate rest = new RestTemplate(new BufferingClientHttpRequestFactory(new SimpleClientHttpRequestFactory()));
  private final String createdPostTitle = "Title" + UUID.randomUUID();
  @Autowired
  RabbitTemplate rabbitTemplate;
  @Autowired
  RabbitAdmin admin;
  private int initialPostsCounts;
  private String currentTestName;

  @BeforeAll
  public void waitForAppToStart() {
    WaitForApp.waitForApp(baseUrl());
    rest.getInterceptors().add((request, body, execution) -> {
      request.getHeaders().add("test-name", currentTestName);
      return execution.execute(request, body);
    });
  }
  @BeforeEach
  final void before(TestInfo testInfo) {
    currentTestName = testInfo.getDisplayName();
    rest.setErrorHandler(
        new DefaultResponseErrorHandler() {
          @Override
          public void handleError(ClientHttpResponse response) throws IOException {
            response.getBody().transferTo(System.err); // dump the server response text to serr to debug easier
            super.handleError(response);
          }
        }
    );
  }
  private static HttpHeaders basicAuth() {
    HttpHeaders headers = new HttpHeaders();
    headers.setBasicAuth("user", "user");
    return headers;
  }

  @Test
  @Order(1)
  void uc1_get_all_posts() {
    GetPostsResponse[] posts = rest.getForObject(baseUrl() + "posts", GetPostsResponse[].class);
    initialPostsCounts = posts.length;
    assertThat(posts)
        .contains(new GetPostsResponse(1L, "Hello world!"))
        .contains(new GetPostsResponse(2L, "Locked Post"));
  }

  @Test
  @Order(10)
  void uc2_get_all_authors() {
    assertThat(rest.getForObject(baseUrl() + "authors", GetAuthorsResponse[].class))
        .contains(new GetAuthorsResponse(1000L, "John DOE", "jdoe@example.com", "Long description"));
  }

  @Test
  @Order(11)
  @Timeout(value = 50, unit = MILLISECONDS)
  void uc2_get_all_authors_again_is_faster_due_to_caching() {
    rest.getForObject(baseUrl() + "authors", GetAuthorsResponse[].class);
  }

  @Test
  @Order(30)
  void uc4_create_post() {
    admin.purgeQueue("post-created-event"); // drain the queue

    HttpEntity<CreatePostRequest> requestEntity = new HttpEntity<>(
        new CreatePostRequest(createdPostTitle, "Some Body", 15L), basicAuth());
    rest.exchange(baseUrl() + "posts", HttpMethod.POST, requestEntity, Void.class);

    Message receive = rabbitTemplate.receive("post-created-event", 300);
    assertThat(receive).describedAs("No message send to Rabbit").isNotNull();
    assertThat(new String(receive.getBody())).contains("Post created");
  }

  @Test
  @Order(40)
  void uc3_get_post_details() {
    GetPostDetailsResponse response = rest.getForObject(baseUrl() + "posts/1", GetPostDetailsResponse.class);
    assertThat(response)
        .extracting(GetPostDetailsResponse::id, GetPostDetailsResponse::title, GetPostDetailsResponse::body)
        .containsExactly(1L, "Hello world!", "European Software Crafters");
  }



  private String newPostId;
  @Test
  @Order(50)
  void uc4_get_posts_showsNewlyCreatedOne() {
    GetPostsResponse[] posts = rest.getForObject(baseUrl() + "posts", GetPostsResponse[].class);
    assertThat(posts).describedAs("The posts after creating a new one").hasSize(initialPostsCounts + 1);
    newPostId = Arrays.stream(posts).filter(p -> p.title().equals(createdPostTitle)).findAny()
        .map(GetPostsResponse::id)
        .orElseThrow().toString();
  }


  @Test
  @Order(60)
  void uc4_get_new_post_details_shows_initial_comment() {
    GetPostDetailsResponse response = rest.getForObject(baseUrl() + "posts/" + newPostId, GetPostDetailsResponse.class);
    assertThat(response.comments()).describedAs("Comments are missing at " + baseUrl() + "posts/" + newPostId).hasSize(1);
  }

  @Test
  @Order(70)
  void uc4_create_post_tx_failed() {
    HttpEntity<CreatePostRequest> requestEntity = new HttpEntity<>(
        new CreatePostRequest("x".repeat(254), "Some Body", 15L), basicAuth());
    assertThatThrownBy(()->rest.exchange(baseUrl() + "posts", HttpMethod.POST, requestEntity, Void.class));
    GetPostsResponse[] posts = rest.getForObject(baseUrl() + "posts", GetPostsResponse[].class);
    assertThat(posts).describedAs("No new post should have been created").hasSize(initialPostsCounts + 1);
  }

  @Test
  @Order(80)
  void uc4_get_new_post_details_showsLoggedInUser_in_comment() {
    GetPostDetailsResponse response = rest.getForObject(baseUrl() + "posts/" + newPostId, GetPostDetailsResponse.class);
    assertThat(response.comments().get(0).name()).isEqualTo("user");
  }


  @AfterAll
  public void END() {
    System.err.println("⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️");
    System.err.println("** Please check the output of the deployed application **");
    System.err.println("⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️⚠️");
  }
}
