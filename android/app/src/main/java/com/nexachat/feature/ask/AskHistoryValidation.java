package com.nexachat.feature.ask;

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
    static final int MAX_RECEIPTS = 8;
    static final int MAX_RECEIPT_LENGTH = 2048;

    @Nullable final List<Boolean> valid;

    AskHistoryValidation(@Nullable List<Boolean> valid) {
        this.valid = valid;
    }

    @Nullable
    List<Boolean> validatedResults(int expectedCount) {
        if (valid == null || valid.size() != expectedCount) {
            return null;
        }
        for (Boolean result : valid) {
            if (result == null) return null;
        }
        return List.copyOf(valid);
    }

    public static final class Request {
        private final List<String> receipts;

        Request(@NonNull List<String> receipts) {
            this.receipts = List.copyOf(receipts);
        }

        @NonNull
        List<String> getReceipts() {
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
        reader.beginObject();
        while (reader.hasNext()) {
            if (!"valid".equals(reader.nextName())) {
                reader.skipValue();
                continue;
            }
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
        }
        reader.endObject();
        return new AskHistoryValidation(valid);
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
        writer.endObject();
    }
}
