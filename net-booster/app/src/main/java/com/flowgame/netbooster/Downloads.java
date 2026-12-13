package com.flowgame.netbooster;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Properties;

/** قائمة التنزيلات المحفوظة: ملف صغير لكل تنزيل. (Java عادي) */
final class Downloads {
    static final String QUEUED = "queued";
    static final String RUNNING = "running";
    static final String PAUSED = "paused";
    static final String DONE = "done";
    static final String FAILED = "failed";

    static final class Item {
        String id;
        String url;
        String name = "";
        String sha = "";
        String status = QUEUED;
        String note = "";
        String validator = "";
        String progress = "";
        long total = -1;
        long done;
        long chunk;
    }

    private final File dir;

    Downloads(File dir) {
        this.dir = dir;
        dir.mkdirs();
    }

    File part(String id) { return new File(dir, id + ".part"); }

    private File meta(String id) { return new File(dir, id + ".properties"); }

    synchronized void save(Item item) {
        Properties p = new Properties();
        p.setProperty("url", item.url);
        p.setProperty("name", item.name);
        p.setProperty("sha", item.sha);
        p.setProperty("status", item.status);
        p.setProperty("note", item.note);
        p.setProperty("validator", item.validator);
        p.setProperty("progress", item.progress);
        p.setProperty("total", Long.toString(item.total));
        p.setProperty("done", Long.toString(item.done));
        p.setProperty("chunk", Long.toString(item.chunk));
        File temp = new File(dir, item.id + ".tmp");
        try (OutputStream out = new FileOutputStream(temp)) {
            p.store(out, null);
        } catch (IOException e) {
            return;
        }
        temp.renameTo(meta(item.id));
    }

    synchronized Item load(String id) {
        Properties p = new Properties();
        try (InputStream in = new FileInputStream(meta(id))) {
            p.load(in);
            Item item = new Item();
            item.id = id;
            item.url = p.getProperty("url");
            item.name = p.getProperty("name", "");
            item.sha = p.getProperty("sha", "");
            item.status = p.getProperty("status", PAUSED);
            item.note = p.getProperty("note", "");
            item.validator = p.getProperty("validator", "");
            item.progress = p.getProperty("progress", "");
            item.total = Long.parseLong(p.getProperty("total", "-1"));
            item.done = Long.parseLong(p.getProperty("done", "0"));
            item.chunk = Long.parseLong(p.getProperty("chunk", "0"));
            return item.url == null ? null : item;
        } catch (IOException | NumberFormatException e) {
            return null;
        }
    }

    /** الأقدم أولاً. */
    synchronized List<Item> list() {
        String[] files = dir.list();
        List<String> ids = new ArrayList<>();
        if (files != null) {
            for (String f : files) {
                if (f.endsWith(".properties")) ids.add(f.substring(0, f.length() - ".properties".length()));
            }
        }
        Collections.sort(ids);
        List<Item> items = new ArrayList<>();
        for (String id : ids) {
            Item item = load(id);
            if (item != null) items.add(item);
        }
        return items;
    }

    synchronized void remove(String id) {
        part(id).delete();
        meta(id).delete();
    }
}
