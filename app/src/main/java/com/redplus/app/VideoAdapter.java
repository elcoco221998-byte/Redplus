package com.redplus.app;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions;
import com.bumptech.glide.request.RequestOptions;

import java.util.ArrayList;
import java.util.List;

/** Lista de videos: inicio, resultados de búsqueda y relacionados (con cabecera opcional). */
class VideoAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

    interface Listener {
        void onVideo(YouTubeApi.Video v);
        void onLoadMore();
    }

    /** Cabecera de la pantalla del video (título, canal, botones). */
    interface HeaderBinder {
        View create(ViewGroup parent);
        void bind(View v);
    }

    private static final int T_HEADER = 0, T_VIDEO = 1, T_COMPACT = 2, T_LOADING = 3;

    private final List<YouTubeApi.Video> items = new ArrayList<>();
    private final Listener listener;
    private final boolean compact;
    private HeaderBinder header;
    private boolean loadingMore;
    private boolean hasMore;

    VideoAdapter(boolean compact, Listener l) {
        this.compact = compact;
        this.listener = l;
    }

    void setHeader(HeaderBinder h) {
        header = h;
        notifyDataSetChanged();
    }

    void refreshHeader() {
        if (header != null) notifyItemChanged(0);
    }

    void set(List<YouTubeApi.Video> list, boolean more) {
        items.clear();
        items.addAll(list);
        hasMore = more;
        loadingMore = false;
        notifyDataSetChanged();
    }

    void add(List<YouTubeApi.Video> list, boolean more) {
        boolean hadMore = hasMore;
        int start = offset() + items.size();
        loadingMore = false;
        hasMore = more;
        if (list.isEmpty()) {
            if (hadMore && !more) notifyItemRemoved(start);
            else if (!hadMore && more) notifyItemInserted(start);
            return;
        }
        items.addAll(list);
        if (hadMore && more) {
            notifyItemRangeInserted(start, list.size());
        } else if (hadMore) {
            notifyItemRemoved(start);
            notifyItemRangeInserted(start, list.size());
        } else if (more) {
            notifyItemRangeInserted(start, list.size() + 1);
        } else {
            notifyItemRangeInserted(start, list.size());
        }
    }

    void clear() {
        items.clear();
        hasMore = false;
        loadingMore = false;
        notifyDataSetChanged();
    }

    List<YouTubeApi.Video> items() { return items; }

    private int offset() { return header != null ? 1 : 0; }

    @Override
    public int getItemCount() {
        return offset() + items.size() + (hasMore ? 1 : 0);
    }

    @Override
    public int getItemViewType(int pos) {
        if (header != null && pos == 0) return T_HEADER;
        if (pos - offset() >= items.size()) return T_LOADING;
        return compact ? T_COMPACT : T_VIDEO;
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
        LayoutInflater inf = LayoutInflater.from(parent.getContext());
        if (type == T_HEADER) return new RecyclerView.ViewHolder(header.create(parent)) {};
        if (type == T_LOADING) {
            ProgressBar pb = new ProgressBar(parent.getContext());
            pb.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(0xFFE50914));
            int p = (int) (16 * parent.getResources().getDisplayMetrics().density);
            pb.setPadding(p, p, p, p);
            pb.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, p * 5));
            return new RecyclerView.ViewHolder(pb) {};
        }
        View v = inf.inflate(type == T_COMPACT ? R.layout.item_video_compact : R.layout.item_video, parent, false);
        return new VH(v);
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder h, int pos) {
        int type = getItemViewType(pos);
        if (type == T_HEADER) {
            header.bind(h.itemView);
            return;
        }
        if (type == T_LOADING) {
            if (!loadingMore && hasMore) {
                loadingMore = true;
                h.itemView.post(listener::onLoadMore);
            }
            return;
        }
        ((VH) h).bind(items.get(pos - offset()));
    }

    void loadMoreFailed() {
        boolean hadMore = hasMore;
        loadingMore = false;
        hasMore = false;
        if (hadMore) notifyItemRemoved(offset() + items.size());
    }

    class VH extends RecyclerView.ViewHolder {
        final ImageView thumb, avatar;
        final TextView title, meta, duration;
        final View thumbBox;

        VH(View v) {
            super(v);
            thumb = v.findViewById(R.id.thumb);
            avatar = v.findViewById(R.id.avatar);
            title = v.findViewById(R.id.title);
            meta = v.findViewById(R.id.meta);
            duration = v.findViewById(R.id.duration);
            thumbBox = v.findViewById(R.id.thumb_box);
            if (thumbBox != null) {
                thumbBox.addOnLayoutChangeListener((view, l, t, r, b, ol, ot, or, ob) -> {
                    int w = r - l;
                    int want = w * 9 / 16;
                    if (w > 0 && view.getHeight() != want) {
                        ViewGroup.LayoutParams lp = view.getLayoutParams();
                        lp.height = want;
                        view.setLayoutParams(lp);
                    }
                });
            }
        }

        void bind(YouTubeApi.Video v) {
            title.setText(v.title);
            meta.setText(v.meta());
            if (v.live) {
                duration.setText("EN VIVO");
                duration.setBackgroundResource(R.drawable.bg_badge_live);
                duration.setVisibility(View.VISIBLE);
            } else {
                duration.setBackgroundResource(R.drawable.bg_badge);
                duration.setText(v.duration);
                duration.setVisibility(v.duration.isEmpty() ? View.GONE : View.VISIBLE);
            }
            Glide.with(thumb).load(v.thumb())
                    .transition(DrawableTransitionOptions.withCrossFade(150))
                    .into(thumb);
            if (avatar != null) {
                if (v.avatar.isEmpty()) {
                    Glide.with(avatar).clear(avatar);
                    avatar.setImageDrawable(null);
                } else {
                    Glide.with(avatar).load(v.avatar).apply(RequestOptions.circleCropTransform()).into(avatar);
                }
            }
            itemView.setOnClickListener(x -> listener.onVideo(v));
        }
    }
}
