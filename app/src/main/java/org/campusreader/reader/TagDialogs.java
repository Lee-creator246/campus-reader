package org.campusreader.reader;

import android.app.AlertDialog;
import android.text.InputFilter;
import android.widget.EditText;
import android.widget.Toast;
import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.notices.NoticeKey;
import org.campusreader.notices.NoticeTag;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Local tag assignment, creation, renaming, and deletion dialogs. */
final class TagDialogs {
    private final ReaderActivity activity;

    TagDialogs(ReaderActivity activity) {
        this.activity = activity;
    }

    void editTags(NoticeKey key) {
        final String p = activity.profile;
        final int token = activity.generation;
        activity.worker.execute(() -> {
            try {
                CampusNoticeStore store = CampusNoticeStore.forProfile(activity, p);
                List<NoticeTag> tags = store.listTags();
                List<NoticeTag> current = store.tags(key);
                Set<Long> selected = new LinkedHashSet<>();
                for (NoticeTag t : current) selected.add(t.id);
                String[] names = new String[tags.size()];
                boolean[] checked = new boolean[tags.size()];
                for (int i = 0; i < tags.size(); i++) {
                    names[i] = tags.get(i).name;
                    checked[i] = selected.contains(tags.get(i).id);
                }
                activity.ui(token, () -> new AlertDialog.Builder(activity)
                        .setTitle("文章标签")
                        .setMultiChoiceItems(names, checked, (d, index, value) -> {
                            if (value) selected.add(tags.get(index).id);
                            else selected.remove(tags.get(index).id);
                        })
                        .setPositiveButton("保存", (d, w) -> activity.worker.execute(() -> {
                            try {
                                CampusNoticeStore db = CampusNoticeStore.forProfile(activity, p);
                                db.setTags(key, selected);
                                activity.ui(token, () -> {
                                    Toast.makeText(activity, "标签已保存", Toast.LENGTH_SHORT).show();
                                    if (!activity.detailVisible) activity.loadCache();
                                });
                            } catch (Exception e) {
                                activity.ui(token, () -> Toast.makeText(activity, "标签保存失败", Toast.LENGTH_SHORT).show());
                            }
                        }))
                        .setNeutralButton("新建标签", (d, w) -> newTag(key))
                        .setNegativeButton("取消", null)
                        .show());
            } catch (Exception e) {
                activity.ui(token, () -> activity.message("无法读取标签"));
            }
        });
    }

    void newTag(NoticeKey attach) {
        EditText name = new EditText(activity);
        name.setHint("标签名称");
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(64)});
        final String p = activity.profile;
        final int token = activity.generation;
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle("新建本地标签")
                .setView(name)
                .setPositiveButton("保存", null)
                .setNegativeButton("取消", null)
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String value = name.getText().toString().trim();
            if (value.isEmpty()) {
                name.setError("请输入名称");
                return;
            }
            activity.worker.execute(() -> {
                try {
                    CampusNoticeStore store = CampusNoticeStore.forProfile(activity, p);
                    NoticeTag tag = store.createTag(value);
                    if (attach != null) store.addTag(attach, tag.id);
                    activity.ui(token, () -> {
                        dialog.dismiss();
                        Toast.makeText(activity, "标签已保存", Toast.LENGTH_SHORT).show();
                        if (attach != null) editTags(attach);
                        else manageTags();
                    });
                } catch (Exception e) {
                    activity.ui(token, () -> name.setError("名称不合法或保存失败"));
                }
            });
        });
    }

    void manageTags() {
        final String p = activity.profile;
        final int token = activity.generation;
        activity.worker.execute(() -> {
            try {
                CampusNoticeStore store = CampusNoticeStore.forProfile(activity, p);
                List<NoticeTag> tags = store.listTags();
                String[] names = new String[tags.size()];
                for (int i = 0; i < names.length; i++) names[i] = tags.get(i).name;
                activity.ui(token, () -> new AlertDialog.Builder(activity)
                        .setTitle("管理本地标签")
                        .setItems(names, (d, index) -> tagActions(tags.get(index)))
                        .setPositiveButton("新建标签", (d, w) -> newTag(null))
                        .setNegativeButton("返回", null)
                        .show());
            } catch (Exception e) {
                activity.ui(token, () -> activity.message("标签读取失败"));
            }
        });
    }

    private void tagActions(NoticeTag tag) {
        new AlertDialog.Builder(activity)
                .setTitle(tag.name)
                .setItems(new String[]{"按此标签筛选", "重命名", "删除标签（保留文章）"}, (d, index) -> {
                    if (index == 0) {
                        activity.listController.filterByTag(tag);
                        return;
                    }
                    final String p = activity.profile;
                    final int token = activity.generation;
                    if (index == 2) {
                        activity.worker.execute(() -> {
                            try {
                                CampusNoticeStore store = CampusNoticeStore.forProfile(activity, p);
                                store.deleteTag(tag.id);
                                activity.ui(token, () -> {
                                    activity.listController.onTagDeleted(p, tag.id);
                                    manageTags();
                                });
                            } catch (Exception e) {
                                activity.ui(token, () -> activity.message("标签删除失败"));
                            }
                        });
                        return;
                    }
                    EditText name = new EditText(activity);
                    name.setText(tag.name);
                    new AlertDialog.Builder(activity)
                            .setTitle("重命名标签")
                            .setView(name)
                            .setPositiveButton("保存", (dialog, w) -> {
                                String value = name.getText().toString().trim();
                                activity.worker.execute(() -> {
                                    try {
                                        CampusNoticeStore store = CampusNoticeStore.forProfile(activity, p);
                                        store.renameTag(tag.id, value);
                                        activity.ui(token, () -> {
                                            activity.loadCache();
                                            manageTags();
                                        });
                                    } catch (Exception e) {
                                        activity.ui(token, () -> Toast.makeText(
                                                activity, "名称重复、不合法或保存失败", Toast.LENGTH_LONG).show());
                                    }
                                });
                            })
                            .setNegativeButton("取消", null)
                            .show();
                })
                .show();
    }
}
