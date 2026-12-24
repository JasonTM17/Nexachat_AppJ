package com.nexachat.feature.notes.api;

import androidx.annotation.Keep;
import androidx.annotation.Nullable;
import com.nexachat.core.network.client.SessionBoundRequest;
import com.nexachat.feature.safety.dto.ReportDto;
import java.util.List;
import retrofit2.Call;
import retrofit2.http.Body;
import retrofit2.http.DELETE;
import retrofit2.http.GET;
import retrofit2.http.POST;
import retrofit2.http.PUT;
import retrofit2.http.Path;
import retrofit2.http.Tag;
public interface NotesApi {
    @GET("api/v1/notes")
    Call<Feed> list(@Tag SessionBoundRequest session);

    @PUT("api/v1/notes/me")
    Call<Note> save(@Body Save body, @Tag SessionBoundRequest session);

    @DELETE("api/v1/notes/{id}")
    Call<Void> delete(@Path("id") String id, @Tag SessionBoundRequest session);

    @POST("api/v1/notes/{id}/reply")
    Call<Reply> reply(@Path("id") String id, @Body Draft body, @Tag SessionBoundRequest session);

    @GET("api/v1/notes/close-friends")
    Call<java.util.List<CloseFriend>> closeFriends(@Tag SessionBoundRequest session);

    @PUT("api/v1/notes/close-friends/{userId}")
    Call<Void> addCloseFriend(@Path("userId") String userId, @Tag SessionBoundRequest session);

    @DELETE("api/v1/notes/close-friends/{userId}")
    Call<Void> removeCloseFriend(@Path("userId") String userId, @Tag SessionBoundRequest session);

    @retrofit2.http.Multipart
    @POST("api/v1/notes/me/image")
    Call<Note> attachImage(
            @retrofit2.http.Part okhttp3.MultipartBody.Part file,
            @Tag SessionBoundRequest session);

    @DELETE("api/v1/notes/me/image")
    Call<Note> clearImage(@Tag SessionBoundRequest session);

    @POST("api/v1/reports")
    Call<ReportDto> report(@Body Report body, @Tag SessionBoundRequest session);

    @Keep
    final class Feed {
        public String serverNow;
        @Nullable public Note own;
        public List<Note> notes;
    }

    @Keep
    final class Note {
        public String id;
        public String displayName;
        public String text;
        public String expiresAt;
        @Nullable public String audience;
        @Nullable public Integer revision;
        @Nullable public String avatarUrl;
        @Nullable public String imageUrl;
        @Nullable public String reportVersion;
        public boolean canReply;
        public boolean moderationHidden;
    }

    @Keep
    final class CloseFriend {
        public String userId;
        public String displayName;
        public boolean selected;
    }

    @Keep
    final class Report {
        public final String targetType = "NOTE";
        public final String targetId;
        public final String expectedNoteVersion;
        public final String reason;
        @Nullable public final String details;

        public Report(String noteId, String version, String reason, @Nullable String details) {
            this.targetId = noteId;
            this.expectedNoteVersion = version;
            this.reason = reason;
            this.details = details;
        }
    }

    @Keep
    final class Save {
        @Nullable public final String noteId;
        public final String text;
        public final String audience;
        @Nullable public final Integer expectedRevision;

        public Save(@Nullable String noteId, String text, String audience, @Nullable Integer expectedRevision) {
            this.noteId = noteId;
            this.text = text;
            this.audience = audience;
            this.expectedRevision = expectedRevision;
        }
    }

    @Keep
    final class Draft {
        public final String clientMessageId;
        public final String text;

        public Draft(String clientMessageId, String text) {
            this.clientMessageId = clientMessageId;
            this.text = text;
        }
    }

    @Keep
    final class Reply {
        public String conversationId;
    }
}
