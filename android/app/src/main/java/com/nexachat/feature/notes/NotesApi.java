package com.nexachat.feature.notes;

import androidx.annotation.Keep;
import androidx.annotation.Nullable;
import com.nexachat.core.network.SessionBoundRequest;
import com.nexachat.feature.safety.ReportDto;
import java.util.List;
import retrofit2.Call;
import retrofit2.http.Body;
import retrofit2.http.DELETE;
import retrofit2.http.GET;
import retrofit2.http.POST;
import retrofit2.http.PUT;
import retrofit2.http.Path;
import retrofit2.http.Tag;

interface NotesApi {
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
        String serverNow;
        @Nullable Note own;
        List<Note> notes;
    }

    @Keep
    final class Note {
        String id;
        String displayName;
        String text;
        String expiresAt;
        @Nullable String audience;
        @Nullable Integer revision;
        @Nullable String avatarUrl;
        @Nullable String imageUrl;
        @Nullable String reportVersion;
        boolean canReply;
        boolean moderationHidden;
    }

    @Keep
    final class CloseFriend {
        String userId;
        String displayName;
        boolean selected;
    }

    @Keep
    final class Report {
        final String targetType = "NOTE";
        final String targetId;
        final String expectedNoteVersion;
        final String reason;
        @Nullable final String details;

        Report(String noteId, String version, String reason, @Nullable String details) {
            this.targetId = noteId;
            this.expectedNoteVersion = version;
            this.reason = reason;
            this.details = details;
        }
    }

    @Keep
    final class Save {
        @Nullable final String noteId;
        final String text;
        final String audience;
        @Nullable final Integer expectedRevision;

        Save(@Nullable String noteId, String text, String audience, @Nullable Integer expectedRevision) {
            this.noteId = noteId;
            this.text = text;
            this.audience = audience;
            this.expectedRevision = expectedRevision;
        }
    }

    @Keep
    final class Draft {
        final String clientMessageId;
        final String text;

        Draft(String clientMessageId, String text) {
            this.clientMessageId = clientMessageId;
            this.text = text;
        }
    }

    @Keep
    final class Reply {
        String conversationId;
    }
}
