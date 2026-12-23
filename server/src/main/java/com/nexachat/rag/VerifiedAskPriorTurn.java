package com.nexachat.rag;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** A prior turn with a receipt issued for this exact question and answer. */
public record VerifiedAskPriorTurn(
        @NotBlank @Size(max = 500) String question,
        @NotBlank @Size(max = 4000) String answer,
        @NotBlank @Size(max = AskHistoryReceiptCodec.MAX_TOKEN_LENGTH) String receipt) {
}
