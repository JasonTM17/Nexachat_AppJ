package com.nexachat.feature.ask;

import com.nexachat.core.network.client.SessionBoundRequest;
import com.nexachat.data.support.SessionOperationTracker;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import okhttp3.Request;
import okhttp3.ResponseBody;
import okio.Timeout;
import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;
import com.nexachat.feature.ask.api.AskApi;
import com.nexachat.feature.ask.dto.AskHistoryValidation;
import com.nexachat.feature.ask.dto.AskRequest;
import com.nexachat.feature.ask.dto.AskResponse;
import com.nexachat.feature.ask.repository.AskRepository;
/** In-memory API and call double for ask tests. */
public final class FakeAskApi implements AskApi {
    public final List<FakeCall<AskResponse>> calls = new ArrayList<>();
    public final List<FakeCall<AskHistoryValidation>> historyCalls = new ArrayList<>();
    public String conversationId;
    public AskRequest request;
    public SessionBoundRequest session;
    public String historyConversationId;
    public AskHistoryValidation.Request historyRequest;
    public SessionBoundRequest historySession;

    public AskRepository repository() {
        return new AskRepository(this, new SessionOperationTracker(), () -> 41L, Schedulers.trampoline());
    }

    @Override
    public Call<AskResponse> ask(String id, AskRequest body, SessionBoundRequest boundSession) {
        conversationId = id;
        request = body;
        session = boundSession;
        FakeCall<AskResponse> call = new FakeCall<>();
        calls.add(call);
        return call;
    }

    @Override
    public Call<AskHistoryValidation> validateHistory(
            String id, AskHistoryValidation.Request body, SessionBoundRequest boundSession) {
        historyConversationId = id;
        historyRequest = body;
        historySession = boundSession;
        FakeCall<AskHistoryValidation> call = new FakeCall<>();
        historyCalls.add(call);
        return call;
    }

    public FakeCall<AskResponse> lastCall() {
        return calls.get(calls.size() - 1);
    }

    public FakeCall<AskHistoryValidation> lastHistoryCall() {
        return historyCalls.get(historyCalls.size() - 1);
    }

    public static final class FakeCall<T> implements Call<T> {
        private Callback<T> callback;
        private boolean executed;
        private boolean canceled;

        @Override
        public void enqueue(Callback<T> value) {
            executed = true;
            callback = value;
        }

        public void succeed(T body) {
            callback.onResponse(this, Response.success(body));
        }

        public void fail(int status, String errorJson) {
            callback.onResponse(this, Response.error(
                    status, ResponseBody.create(null, errorJson)));
        }

        public void fail(IOException failure) {
            callback.onFailure(this, failure);
        }

        @Override public Response<T> execute() { throw new UnsupportedOperationException(); }
        @Override public boolean isExecuted() { return executed; }
        @Override public void cancel() { canceled = true; }
        @Override public boolean isCanceled() { return canceled; }
        @Override public Call<T> clone() { return new FakeCall<>(); }
        @Override public Request request() {
            return new Request.Builder().url("http://localhost/").build();
        }
        @Override public Timeout timeout() { return Timeout.NONE; }
    }
}
