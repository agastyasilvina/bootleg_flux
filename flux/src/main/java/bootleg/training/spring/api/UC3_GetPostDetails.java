package bootleg.training.spring.api;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import bootleg.training.spring.api.UC3_GetPostDetails.GetPostDetailsResponse.CommentResponse;
import bootleg.training.spring.sql.Comment;
import bootleg.training.spring.sql.CommentRepo;
import bootleg.training.spring.sql.Post;
import bootleg.training.spring.sql.PostRepo;

import java.util.List;

@Slf4j
@RestController
@RequiredArgsConstructor
public class UC3_GetPostDetails {
  private final PostRepo postRepo;
  private final CommentRepo commentRepo;

  public record GetPostDetailsResponse(long id, String title, String body, List<CommentResponse> comments) {
    GetPostDetailsResponse(Post post, List<CommentResponse> comments) {
      this(post.id(), post.title(), post.body(), comments);
    }

    public record CommentResponse(String text, String name) {
      CommentResponse(Comment comment) {
        this(comment.comment(), comment.name());
      }
    }
  }

  @GetMapping("posts/{postId}")
  public Mono<GetPostDetailsResponse> getPostDetails(@PathVariable long postId) {
    return Mono.zip(
        postRepo.findById(postId),
        commentRepo.findByPostId(postId)
            .map(CommentResponse::new)
            .collectList(),
        (post, comments) -> new GetPostDetailsResponse(post, comments));
  }
}
