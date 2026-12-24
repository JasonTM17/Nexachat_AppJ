package com.nexachat.feature.ask.dto;

import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.squareup.moshi.JsonAdapter;
import com.squareup.moshi.JsonClass;
import com.squareup.moshi.JsonDataException;
import com.squareup.moshi.JsonReader;
import com.squareup.moshi.JsonWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
/** Positional validation result for the receipt list in one request. */
@JsonClass(generateAdapter = true, generator = "nexachat")
public final class AskHistoryValidation {
    public static final int MAX_RECEIPTS = 8;
    public static final int MAX_RECEIPT_LENGTH = 2048;

    @Nullable public final List<Boolean> valid;
    @Nullable public final List<String> reasons;

    public AskHistoryValidation(@Nullable List<Boolean> valid) {
        this(valid, null);
    }

    public AskHistoryValidation(@Nullable List<Boolean> valid, @Nullable List<String> reasons) {
        this.valid = valid;
        this.reasons = reasons;
    }

    @Nullable
    public List<Boolean> validatedResults(int expectedCount) {
        if (valid == null || valid.size() != expectedCount) {
            return null;
        }
        for (Boolean result : valid) {
            if (result == null) return null;
        }
        return List.copyOf(valid);
    }

    /**
     * Positional verdict reasons ({@code VALID}/{@code STALE}/{@code REVOKED}) aligned with
     * {@link #validatedResults}; null when omitted by older backends.
     */
    @Nullable
    public List<String> validatedReasons(int expectedCount) {
        if (reasons == null || reasons.size() != expectedCount) {
            return null;
        }
        for (String reason : reasons) {
            if (reason == null) return null;
        }
        return List.copyOf(reasons);
    }

    public static final class Request {
        private final List<String> receipts;

        public Request(@NonNull List<String> receipts) {
            this.receipts = List.copyOf(receipts);
        }

        @NonNull
        public List<String> getReceipts() {
            return receipts;
        }
    }
}

/** Moshi loads this per-type adapter by name. Keep that name in release builds. */
@Keep
final class AskHistoryValidationJsonAdapter extends JsonAdapter<AskHistoryValidation> {
    @Override
    public AskHistoryValidation fromJson(JsonReader reader) throws IOException {
        List<Boolean> valid = null;
        List<String> reasons = null;
        reader.beginObject();
        while (reader.hasNext()) {
            String field = reader.nextName();
            if ("valid".equals(field)) {
                if (valid != null) {
                    throw new JsonDataException("Duplicate history validation results at " + reader.getPath());
                }
                valid = new ArrayList<>(AskHistoryValidation.MAX_RECEIPTS);
                reader.beginArray();
                while (reader.hasNext()) {
                    if (valid.size() == AskHistoryValidation.MAX_RECEIPTS) {
                        throw new JsonDataException("Too many history validation results at " + reader.getPath());
                    }
                    valid.add(reader.nextBoolean());
                }
                reader.endArray();
            } else if ("reasons".equals(field)) {
                if (reasons != null) {
                    throw new JsonDataException("Duplicate history validation reasons at " + reader.getPath());
                }
                reasons = new ArrayList<>(AskHistoryValidation.MAX_RECEIPTS);
                reader.beginArray();
                while (reader.hasNext()) {
                    if (reasons.size() == AskHistoryValidation.MAX_RECEIPTS) {
                        throw new JsonDataException("Too many history validation reasons at " + reader.getPath());
                    }
                    reasons.add(reader.nextString());
                }
                reader.endArray();
            } else {
                reader.skipValue();
            }
        }
        reader.endObject();
        return new AskHistoryValidation(valid, reasons);
    }

    @Override
    public void toJson(JsonWriter writer, AskHistoryValidation value) throws IOException {
        writer.beginObject();
        if (value.valid != null) {
            writer.name("valid").beginArray();
            for (Boolean result : value.valid) {
                writer.value(result);
            }
            writer.endArray();
        }
        if (value.reasons != null) {
            writer.name("reasons").beginArray();
            for (String reason : value.reasons) {
                writer.value(reason);
            }
            writer.endArray();
        }
        writer.endObject();
    }
}
