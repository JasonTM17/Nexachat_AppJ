package com.nexachat.rag.support;

import com.nexachat.summary.model.SummaryLanguage;
import java.util.List;
import com.nexachat.rag.dto.AskResponse;
import com.nexachat.rag.model.AskMode;
import com.nexachat.rag.model.AskReason;
/**
 * Additive, content-free guidance for the Ask response. Suggestions and hints are fixed
 * localized templates chosen only by response mode/reason and language. They never read
 * message bodies, question text or excluded/opted-out material, and are capped by
 * {@link AskResponse}.
 */
public final class AskGuidance {

    private static final List<String> ANSWER_VI = List.of(
            "Còn địa điểm thì sao?",
            "Còn thời gian thì sao?",
            "Ai phụ trách việc này?");
    private static final List<String> ANSWER_EN = List.of(
            "What about the location?",
            "What about the time?",
            "Who is responsible for this?");
    private static final List<String> NOT_FOUND_VI = List.of(
            "Tóm tắt nội dung chính của cuộc trò chuyện",
            "Có việc gì cần làm tiếp theo?",
            "Ai đã nhắc đến chủ đề này?");
    private static final List<String> NOT_FOUND_EN = List.of(
            "Summarize the main points of this chat",
            "What are the action items?",
            "Who mentioned this topic?");

    private static final String VI_NO_EVIDENCE =
            "Chưa thấy thông tin khớp trong các tin nhắn được phép sử dụng. Thử nêu tên người gửi, "
                    + "tên sự kiện hoặc mốc thời gian (ngày, giờ, địa điểm) để tìm đúng phần hội thoại.";
    private static final String EN_NO_EVIDENCE =
            "No matching information was found in the messages available for AI. Try naming the sender, "
                    + "the event, or a time (date, clock time, venue) to locate the right part of the chat.";
    private static final String VI_PROVIDER_ERROR =
            "Trợ lý AI chưa trả lời được do lỗi tạm thời. Thử lại sau ít giây, hoặc nêu tên người, "
                    + "sự kiện hay mốc thời gian để tìm trực tiếp trong tin nhắn.";
    private static final String EN_PROVIDER_ERROR =
            "The AI assistant could not answer because of a temporary provider error. Try again shortly, "
                    + "or name the person, event, or time so the answer can be found directly in the chat.";
    private static final String VI_BUSY =
            "Trợ lý AI đang bận hoặc hết thời gian chờ. Thử lại sau ít giây; câu hỏi ngắn có tên người "
                    + "hoặc sự kiện sẽ dễ khớp hơn.";
    private static final String EN_BUSY =
            "The AI assistant is busy or ran out of time. Try again shortly; a shorter question naming "
                    + "a person or event is easier to match.";
    private static final String VI_CONTEXT_CHANGED =
            "Cuộc trò chuyện vừa thay đổi trong lúc xử lý. Gửi lại câu hỏi để dùng nội dung mới nhất.";
    private static final String EN_CONTEXT_CHANGED =
            "The conversation changed while this question was being processed. Send it again to use the latest messages.";
    private static final String VI_CONSENT =
            "Cần bật đồng ý dùng AI cho tài khoản để trả lời câu hỏi này, hoặc nêu tên người, sự kiện, "
                    + "ngày giờ để tìm trực tiếp trong tin nhắn.";
    private static final String EN_CONSENT =
            "AI consent needs to be enabled for this account to answer this question, or name the person, "
                    + "event, or time to find it directly in the chat.";
    private static final String VI_SUPPRESSED =
            "Một phần ngữ cảnh đang bị hạn chế hoặc thay đổi. Thử hỏi theo tên người gửi hoặc sự kiện cụ thể.";
    private static final String EN_SUPPRESSED =
            "Part of the context is restricted or changed. Try asking with the sender's name or a specific event.";
    private static final String VI_INJECTION =
            "Câu hỏi có yêu cầu thay đổi hướng dẫn của trợ lý nên không được xử lý. Hãy hỏi về nội dung "
                    + "cuộc trò chuyện (tên người, sự kiện, thời gian, địa điểm).";
    private static final String EN_INJECTION =
            "The question asked to change the assistant's instructions, so it was not processed. Ask about "
                    + "the conversation content (people, events, time, or venue).";
    private static final String VI_DISABLED =
            "Tính năng hỏi AI đang tắt. Thử lại khi tính năng được bật, hoặc nêu tên người, sự kiện, ngày giờ.";
    private static final String EN_DISABLED =
            "Ask AI is disabled right now. Try again when it is enabled, or name the person, event, or time.";
    private static final String VI_GENERIC =
            "Chưa thể trả lời từ nội dung hiện có. Thử nêu tên người, sự kiện hoặc mốc thời gian để tìm đúng tin nhắn.";
    private static final String EN_GENERIC =
            "This cannot be answered from the current content yet. Try naming the person, event, or time to locate the right message.";

    private AskGuidance() {
    }

    public static AskResponse apply(AskResponse response, SummaryLanguage language) {
        if (response == null) {
            return null;
        }
        boolean vietnamese = language == SummaryLanguage.VI;
        if (response.mode() == AskMode.NOT_FOUND) {
            return response.withGuidance(
                    vietnamese ? NOT_FOUND_VI : NOT_FOUND_EN,
                    clarificationHint(response.notFoundReason(), vietnamese));
        }
        return response.withGuidance(vietnamese ? ANSWER_VI : ANSWER_EN, null);
    }

    public static String clarificationHint(AskReason reason, boolean vietnamese) {
        if (reason == null) {
            return vietnamese ? VI_NO_EVIDENCE : EN_NO_EVIDENCE;
        }
        return switch (reason) {
            case NO_EVIDENCE, LOW_SCORE -> vietnamese ? VI_NO_EVIDENCE : EN_NO_EVIDENCE;
            case PROVIDER_ERROR -> vietnamese ? VI_PROVIDER_ERROR : EN_PROVIDER_ERROR;
            case BULKHEAD_REJECTED, TIMEOUT, SINGLE_FLIGHT_TIMEOUT -> vietnamese ? VI_BUSY : EN_BUSY;
            case CONTEXT_CHANGED -> vietnamese ? VI_CONTEXT_CHANGED : EN_CONTEXT_CHANGED;
            case CONSENT_REQUIRED -> vietnamese ? VI_CONSENT : EN_CONSENT;
            case CONTEXT_SUPPRESSED -> vietnamese ? VI_SUPPRESSED : EN_SUPPRESSED;
            case PROMPT_INJECTION -> vietnamese ? VI_INJECTION : EN_INJECTION;
            case RAG_DISABLED -> vietnamese ? VI_DISABLED : EN_DISABLED;
            default -> vietnamese ? VI_GENERIC : EN_GENERIC;
        };
    }
}
