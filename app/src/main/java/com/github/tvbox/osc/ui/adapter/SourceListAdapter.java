package com.github.tvbox.osc.ui.adapter;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.bean.SourceItem;

import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/**
 * 源订阅清单适配器。
 */
public class SourceListAdapter extends ListAdapter<SourceItem, SourceListAdapter.SourceViewHolder> {

    public interface OnItemClickListener {
        void onSourceClick(SourceItem item);
    }

    static class SourceViewHolder extends RecyclerView.ViewHolder {
        SourceViewHolder(@NonNull @NotNull View itemView) {
            super(itemView);
        }
    }

    private final OnItemClickListener listener;
    private final List<SourceItem> data = new ArrayList<>();

    public SourceListAdapter(OnItemClickListener listener) {
        super(new DiffUtil.ItemCallback<SourceItem>() {
            @Override
            public boolean areItemsTheSame(@NonNull @NotNull SourceItem oldItem, @NonNull @NotNull SourceItem newItem) {
                return oldItem.getUrl().equals(newItem.getUrl());
            }

            @Override
            public boolean areContentsTheSame(@NonNull @NotNull SourceItem oldItem, @NonNull @NotNull SourceItem newItem) {
                return oldItem.getUrl().equals(newItem.getUrl())
                        && oldItem.getName().equals(newItem.getName())
                        && oldItem.getSource().equals(newItem.getSource());
            }
        });
        this.listener = listener;
    }

    public void setData(List<SourceItem> list) {
        data.clear();
        if (list != null) {
            data.addAll(list);
        }
        notifyDataSetChanged();
    }

    @Override
    public int getItemCount() {
        return data.size();
    }

    @NonNull
    @NotNull
    @Override
    public SourceViewHolder onCreateViewHolder(@NonNull @NotNull ViewGroup parent, int viewType) {
        return new SourceViewHolder(LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_source, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull @NotNull SourceViewHolder holder, int position) {
        SourceItem item = data.get(position);
        String source = item.getSource();
        String name = (source == null || source.isEmpty()) ? item.getName() : item.getName() + "  ·  " + source;
        ((TextView) holder.itemView.findViewById(R.id.tvSourceName)).setText(name);
        ((TextView) holder.itemView.findViewById(R.id.tvSourceUrl)).setText(item.getUrl());
        holder.itemView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (listener != null) {
                    listener.onSourceClick(item);
                }
            }
        });
    }
}
