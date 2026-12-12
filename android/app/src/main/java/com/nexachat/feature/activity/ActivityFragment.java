package com.nexachat.feature.activity;

import android.os.Bundle;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.navigation.NavController;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.nexachat.R;
import com.nexachat.core.network.ApiResult;
import com.nexachat.databinding.FragmentActivityBinding;
import dagger.hilt.android.AndroidEntryPoint;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.ArrayList;
import java.util.List;
import javax.inject.Inject;

@AndroidEntryPoint
public final class ActivityFragment extends Fragment {

    @Inject ActivityApi activityApi;

    private final CompositeDisposable disposables = new CompositeDisposable();
    @Nullable private FragmentActivityBinding binding;
    @Nullable private ActivityAdapter adapter;
    @Nullable private String nextCursor;
    private final List<ActivityDto.ActivityItem> items = new ArrayList<>();
    private boolean loading;

    public ActivityFragment() {
        super(R.layout.fragment_activity);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        binding = FragmentActivityBinding.bind(view);
        adapter = new ActivityAdapter(this::openTarget);
        binding.activityToolbar.setNavigationOnClickListener(
                ignored -> NavHostFragment.findNavController(this).navigateUp());
        binding.activityList.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.activityList.setAdapter(adapter);
        // Paginate with the server cursor when the list nears its end; the loading
        // flag keeps overlapping scroll events from firing duplicate pages.
        binding.activityList.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                if (binding == null || adapter == null || loading) {
                    return;
                }
                LinearLayoutManager layout =
                        (LinearLayoutManager) recyclerView.getLayoutManager();
                if (layout != null && layout.findLastVisibleItemPosition()
                        >= adapter.getItemCount() - 3) {
                    loadNextPage();
                }
            }
        });
        binding.activityRefresh.setOnRefreshListener(() -> loadFirstPage(true));
        binding.activityMarkAllRead.setOnClickListener(ignored -> markAllRead());
        binding.activityError.setMessage(getString(R.string.activity_error));
        binding.activityError.setOnRetry(() -> loadFirstPage(false));
        loadFirstPage(false);
    }

    private void loadFirstPage(boolean refresh) {
        if (loading || binding == null) return;
        loading = true;
        binding.activityError.setVisibility(View.GONE);
        if (!refresh && items.isEmpty()) {
            binding.activityEmpty.setVisibility(View.GONE);
            binding.activityLoading.setVisibility(View.VISIBLE);
        }
        disposables.add(ApiResult.safeApiCall(activityApi.list(30, null))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(res -> {
                    loading = false;
                    if (binding == null) return;
                    binding.activityLoading.setVisibility(View.GONE);
                    binding.activityRefresh.setRefreshing(false);
                    if (res instanceof ApiResult.Success<ActivityDto.ActivityPage> ok
                            && ok.getBody() != null) {
                        items.clear();
                        if (ok.getBody().items != null) {
                            items.addAll(ok.getBody().items);
                        }
                        nextCursor = ok.getBody().nextCursor;
                        if (adapter != null) {
                            adapter.submitList(new ArrayList<>(items));
                        }
                        binding.activityError.setVisibility(View.GONE);
                        binding.activityEmpty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
                        binding.activityMarkAllRead.setVisibility(
                                ok.getBody().unreadCount > 0 ? View.VISIBLE : View.GONE);
                    } else {
                        showLoadError();
                    }
                }, err -> {
                    loading = false;
                    if (binding == null) return;
                    binding.activityLoading.setVisibility(View.GONE);
                    binding.activityRefresh.setRefreshing(false);
                    showLoadError();
                }));
    }

    /** Loads the next activity page with the stored cursor; a blank cursor means exhausted. */
    private void loadNextPage() {
        String cursor = nextCursor;
        if (loading || binding == null || cursor == null || cursor.isBlank()) {
            return;
        }
        loading = true;
        disposables.add(ApiResult.safeApiCall(activityApi.list(30, cursor))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(res -> {
                    loading = false;
                    if (binding == null) return;
                    if (res instanceof ApiResult.Success<ActivityDto.ActivityPage> ok
                            && ok.getBody() != null) {
                        nextCursor = ok.getBody().nextCursor;
                        if (ok.getBody().items != null && !ok.getBody().items.isEmpty()) {
                            items.addAll(ok.getBody().items);
                            if (adapter != null) {
                                adapter.submitList(new ArrayList<>(items));
                            }
                        }
                    }
                }, err -> {
                    loading = false;
                }));
    }

    private void showLoadError() {
        if (binding == null) return;
        if (items.isEmpty()) {
            binding.activityEmpty.setVisibility(View.GONE);
            binding.activityError.setVisibility(View.VISIBLE);
        } else {
            binding.activityError.setVisibility(View.GONE);
            binding.activityEmpty.setVisibility(View.GONE);
        }
    }

    private void markAllRead() {
        disposables.add(ApiResult.safeApiCall(activityApi.markRead(new ActivityDto.MarkReadRequest(null)))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(res -> {
                    if (binding != null) {
                        loadFirstPage(true);
                    }
                }, ignored -> { }));
    }

    private void openTarget(@NonNull ActivityDto.ActivityItem item) {
        if (item.id != null && !item.read) {
            item.read = true;
            // Deliberately keep read-receipt fire-and-forget outside view `disposables`
            // so immediate navigation teardown in onDestroyView() does not cancel it.
            ApiResult.safeApiCall(
                            activityApi.markRead(new ActivityDto.MarkReadRequest(List.of(item.id))))
                    .subscribeOn(Schedulers.io())
                    .subscribe(ignored -> { }, err -> { });
        }
        NavController nav = NavHostFragment.findNavController(this);
        String kind = item.kind == null ? "" : item.kind;
        if (("POST_REACTION".equals(kind) || "POST_COMMENT".equals(kind)) && item.targetId != null) {
            Bundle args = new Bundle();
            args.putString("postId", item.targetId);
            nav.navigate(R.id.postDetailFragment, args);
        } else if ("NOTE_REPLY".equals(kind) && item.targetId != null) {
            Bundle args = new Bundle();
            args.putString("conversationId", item.targetId);
            nav.navigate(R.id.chatFragment, args);
        } else if ("CONTACT_ADDED".equals(kind)) {
            nav.navigate(R.id.contactsFragment);
        }
    }

    @Override
    public void onDestroyView() {
        disposables.clear();
        // Cancelling in-flight loads must also release the loading flag, otherwise a
        // recreated view would refuse every subsequent page with a stuck `loading`.
        loading = false;
        nextCursor = null;
        if (binding != null) {
            binding.activityList.setAdapter(null);
        }
        adapter = null;
        binding = null;
        super.onDestroyView();
    }
}
