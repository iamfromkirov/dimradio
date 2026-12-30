package ru.dimradio;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Порядок воспроизведения по папкам. Для папки сначала идут её собственные аудиофайлы,
 * затем подпапки по очереди. Когда папка кончилась, играет следующая папка того же уровня,
 * а если и они кончились — следующая папка уровнем выше, и так до корня.
 */
final class AudioLibrary {
    private static final List<String> EXTENSIONS = Arrays.asList(
            "mp3", "m4a", "m4b", "aac", "flac", "ogg", "oga", "opus", "wav");

    private AudioLibrary() {
    }

    static boolean isAudio(File file) {
        String name = file.getName().toLowerCase(Locale.ROOT);
        int dot = name.lastIndexOf('.');
        return dot > 0 && EXTENSIONS.contains(name.substring(dot + 1));
    }

    static List<File> folders(File dir) {
        return children(dir, true);
    }

    static List<File> files(File dir) {
        return children(dir, false);
    }

    private static List<File> children(File dir, boolean folders) {
        List<File> result = new ArrayList<>();
        File[] all = dir.listFiles();
        if (all == null) return result;
        for (File file : all) {
            if (file.getName().startsWith(".")) continue;
            if (folders ? file.isDirectory() : (file.isFile() && isAudio(file))) result.add(file);
        }
        Collections.sort(result, (a, b) -> {
            int c = compareNames(a.getName(), b.getName());
            return c != 0 ? c : a.getName().compareTo(b.getName());
        });
        return result;
    }

    /** Следующий файл после данного или null, если дальше играть нечего. */
    static File next(File file, File root) {
        File dir = file.getParentFile();
        if (dir == null) return null;
        List<File> files = files(dir);
        int index = indexOf(files, file);
        if (index + 1 < files.size()) return files.get(index + 1);
        for (File sub : folders(dir)) {
            File first = firstIn(sub);
            if (first != null) return first;
        }
        return nextAfter(dir, root);
    }

    /** Предыдущий файл или null, если данный — самый первый. */
    static File prev(File file, File root) {
        File dir = file.getParentFile();
        if (dir == null) return null;
        List<File> files = files(dir);
        int index = indexOf(files, file);
        if (index > 0) return files.get(index - 1);
        return prevBefore(dir, root);
    }

    /** Первый файл в папке с учётом подпапок. */
    private static File firstIn(File dir) {
        List<File> files = files(dir);
        if (!files.isEmpty()) return files.get(0);
        for (File sub : folders(dir)) {
            File first = firstIn(sub);
            if (first != null) return first;
        }
        return null;
    }

    private static File lastIn(File dir) {
        List<File> subs = folders(dir);
        for (int i = subs.size() - 1; i >= 0; i--) {
            File last = lastIn(subs.get(i));
            if (last != null) return last;
        }
        List<File> files = files(dir);
        return files.isEmpty() ? null : files.get(files.size() - 1);
    }

    /** Первый файл после всей папки dir: следующие папки того же уровня, потом выше. */
    private static File nextAfter(File dir, File root) {
        while (!dir.equals(root)) {
            File parent = dir.getParentFile();
            if (parent == null) return null;
            List<File> siblings = folders(parent);
            for (int i = siblings.indexOf(dir) + 1; i < siblings.size(); i++) {
                File first = firstIn(siblings.get(i));
                if (first != null) return first;
            }
            dir = parent;
        }
        return null;
    }

    /** Последний файл перед началом папки dir. */
    private static File prevBefore(File dir, File root) {
        while (!dir.equals(root)) {
            File parent = dir.getParentFile();
            if (parent == null) return null;
            List<File> siblings = folders(parent);
            for (int i = siblings.indexOf(dir) - 1; i >= 0; i--) {
                File last = lastIn(siblings.get(i));
                if (last != null) return last;
            }
            List<File> own = files(parent);
            if (!own.isEmpty()) return own.get(own.size() - 1);
            dir = parent;
        }
        return null;
    }

    /** Если файл пропал из папки, считаем, что он стоял перед всеми. */
    private static int indexOf(List<File> files, File file) {
        return files.indexOf(file);
    }

    /** Сравнение имён без учёта регистра, числа по значению: 2 раньше 10. */
    static int compareNames(String a, String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            char x = a.charAt(i);
            char y = b.charAt(j);
            if (Character.isDigit(x) && Character.isDigit(y)) {
                int i2 = i;
                while (i2 < a.length() && Character.isDigit(a.charAt(i2))) i2++;
                int j2 = j;
                while (j2 < b.length() && Character.isDigit(b.charAt(j2))) j2++;
                String na = stripZeros(a.substring(i, i2));
                String nb = stripZeros(b.substring(j, j2));
                if (na.length() != nb.length()) return na.length() - nb.length();
                int c = na.compareTo(nb);
                if (c != 0) return c;
                i = i2;
                j = j2;
            } else {
                int c = Character.compare(Character.toLowerCase(x), Character.toLowerCase(y));
                if (c != 0) return c;
                i++;
                j++;
            }
        }
        return (a.length() - i) - (b.length() - j);
    }

    private static String stripZeros(String digits) {
        int k = 0;
        while (k < digits.length() && digits.charAt(k) == '0') k++;
        return digits.substring(k);
    }

    static String displayName(String path) {
        String name = new File(path).getName();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
