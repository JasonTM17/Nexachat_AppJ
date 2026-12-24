package com.nexachat.feature.feed.adapter;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import androidx.fragment.app.FragmentManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.nexachat.R;
import com.nexachat.databinding.ItemUserSearchBinding;
import com.nexachat.databinding.SheetReactionPeopleBinding;
import com.nexachat.feature.ui.ui.NexaBottomSheetFragment;
import dagger.hilt.android.AndroidEntryPoint;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.ArrayList;
import java.util.List;
import javax.inject.Inject;
import com.nexachat.feature.feed.repository.FeedRepository;
@AndroidEntryPoint
public final class ReactionPeopleSheet extends NexaBottomSheetFragment {
    private static final String TAG = "feed_reaction_people";
    @Inject public FeedRepository repository;
    private final CompositeDisposable requests = new CompositeDisposable();

    public static void show(FragmentManager manager, String postId, String emoji) {
        if (manager.isStateSaved() || manager.findFragmentByTag(TAG) != null) return;
        Bundle args = new Bundle();
        args.putString("postId", postId);
        args.putString("emoji", emoji);
        ReactionPeopleSheet sheet = new ReactionPeopleSheet();
        sheet.setArguments(args);
        sheet.show(manager, TAG);
    }

    @Override @NonNull
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup parent,
                             @Nullable Bundle state) {
        return SheetReactionPeopleBinding.inflate(inflater, parent, false).getRoot();
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        super.onViewCreated(view, state);
        var ui = SheetReactionPeopleBinding.bind(view);
        applySheetInsets(view);
        ui.peopleTitle.setText(getString(R.string.feed_people, requireArguments().getString("emoji")));
        ViewCompat.setAccessibilityHeading(ui.peopleTitle, true);
        PeopleAdapter adapter = new PeopleAdapter();
        ui.peopleList.setLayoutManager(new LinearLayoutManager(requireContext()));
        ui.peopleList.setAdapter(adapter);
        load(ui, adapter, null);
    }

    private void load(SheetReactionPeopleBinding ui, PeopleAdapter adapter, @Nullable String cursor) {
        ui.peopleProgress.setVisibility(View.VISIBLE);
        ui.peopleMore.setVisibility(View.GONE);
        ui.peopleStatus.setVisibility(View.GONE);
        Bundle args = requireArguments();
        requests.add(repository.reactionPeople(args.getString("postId"), args.getString("emoji"), cursor)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(page -> {
                    ui.peopleProgress.setVisibility(View.GONE);
                    int start = adapter.getItemCount();
                    adapter.items.addAll(page.items());
                    adapter.notifyItemRangeInserted(start, page.items().size());
                    if (page.nextCursor() != null) {
                        ui.peopleMore.setText(R.string.feed_people_more);
                        ui.peopleMore.setOnClickListener(v -> load(ui, adapter, page.nextCursor()));
                        ui.peopleMore.setVisibility(View.VISIBLE);
                    } else if (adapter.getItemCount() == 0) {
                        ui.peopleStatus.setText(R.string.feed_people_empty);
                        ui.peopleStatus.setVisibility(View.VISIBLE);
                    }
                }, error -> {
                    ui.peopleProgress.setVisibility(View.GONE);
                    ui.peopleStatus.setText(R.string.feed_people_error);
                    ui.peopleStatus.setVisibility(View.VISIBLE);
                    ui.peopleMore.setText(R.string.action_retry);
                    ui.peopleMore.setOnClickListener(v -> load(ui, adapter, cursor));
                    ui.peopleMore.setVisibility(View.VISIBLE);
                }));
    }

    @Override public void onDestroyView() {
        requests.clear();
        super.onDestroyView();
    }

    private static final class Person extends RecyclerView.ViewHolder {
        public final ItemUserSearchBinding ui;
        public Person(ItemUserSearchBinding ui) {
            super(ui.getRoot());
            this.ui = ui;
            ui.subtitle.setVisibility(View.GONE);
        }
    }

    private static final class PeopleAdapter extends RecyclerView.Adapter<Person> {
        public final List<FeedRepository.Author> items = new ArrayList<>();

        @Override public int getItemCount() { return items.size(); }

        @Override @NonNull public Person onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            return new Person(ItemUserSearchBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false));
        }

        @Override public void onBindViewHolder(@NonNull Person holder, int position) {
            var person = items.get(position);
            String name = person.displayName();
            if (name == null || name.isBlank()) {
                name = holder.itemView.getContext().getString(R.string.feed_author_unavailable);
            }
            holder.ui.name.setText(name);
            holder.ui.avatar.setName(name);
            holder.ui.avatar.setAvatarUrl(person.avatarUrl());
        }
    }
}
