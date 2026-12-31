package dfgg.feedback;

import dfgg.feedback.dto.FeedbackRequest;
import dfgg.feedback.dto.FeedbackResponse;
import org.springframework.stereotype.Service;

@Service
public class FeedbackService {
    private final FeedbackRepository feedbackRepository;

    public FeedbackService(FeedbackRepository feedbackRepository) {
        this.feedbackRepository = feedbackRepository;
    }

    public FeedbackResponse save(FeedbackRequest request) {
        Feedback feedback = Feedback.create(request.date(), request.content());
        Feedback saveFeedback = feedbackRepository.save(feedback);
        return FeedbackResponse.from(saveFeedback);
    }
}
