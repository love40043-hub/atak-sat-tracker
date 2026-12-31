package com.atakmap.plugins.sattracker.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 双行元素（TLE）解析。兼容 3 行（名称+TLE1+TLE2）与 2 行格式，
 * 也容忍行尾空白、CRLF、以及被聊天软件软换行破坏后重新拼合的情况。
 */
public final class Tle {

    public String name = "";
    public int satnum;
    public int epochYear;      // 四位年份
    public double epochDay;    // 一年中的第几天（1.0 起）
    public double bstar;
    public double inclo;       // rad
    public double nodeo;       // rad
    public double ecco;
    public double argpo;       // rad
    public double mo;          // rad
    public double noRevDay;    // rev/day
    /** 原始两行文本，存档时原样写回，避免重新格式化丢精度 */
    public String raw1 = "";
    public String raw2 = "";

    private Tle() {}

    /** 从整段文本中解析出所有卫星，忽略空行与非法块。 */
    public static List<Tle> parseAll(String text) {
        List<Tle> out = new ArrayList<>();
        if (text == null) return out;

        String[] raw = presplit(text.replace("\r", "")).split("\n");
        List<String> lines = new ArrayList<>();
        for (String l : raw) {
            String t = l.trim();
            if (t.isEmpty()) continue;
            // 去掉常见的行首标记
            if (t.startsWith("<") && t.endsWith(">")) continue;
            lines.add(t);
        }

        int i = 0;
        String pendingName = null;
        while (i < lines.size()) {
            String l = lines.get(i);
            if (l.startsWith("1 ") && i + 1 < lines.size() && lines.get(i + 1).startsWith("2 ")) {
                Tle t = parsePair(pendingName, l, lines.get(i + 1));
                if (t != null) out.add(t);
                pendingName = null;
                i += 2;
            } else if (l.startsWith("1 ") || l.startsWith("2 ")) {
                i++;
            } else {
                pendingName = l;
                i++;
            }
        }
        return out;
    }

    /**
     * 把被压成一行的 TLE 重新分段。
     *
     * 很多人是从网页或聊天窗口里整段复制的，行尾换行会丢，三行黏成一行：
     *   JAMX01 (JINGAN DREAM STAR) 1 00470U 26195F ... 09999 2 00470 97.5351 ...
     * 这里按 "1 NNNNN" / "2 NNNNN" 这两个行首标记切回去，名称留在前面。
     */
    static String presplit(String text) {
        StringBuilder out = new StringBuilder(text.length() + 64);
        for (String line : text.split("\n")) {
            String s = line.trim();
            if (s.length() > 90) {
                int i1 = markerAt(s, '1');
                int i2 = markerAt(s, '2');
                if (i1 >= 0 && i2 > i1) {
                    if (i1 > 0) {
                        String nm = s.substring(0, i1).trim();
                        if (!nm.isEmpty()) out.append(nm).append('\n');
                    }
                    out.append(s, i1, i2).append('\n');
                    out.append(s.substring(i2)).append('\n');
                    continue;
                }
            }
            out.append(line).append('\n');
        }
        return out.toString();
    }

    /** 找 "1 00470U" / "2 00470" 这类行首：前面是空格或串首，后面是空格+5 位编号。 */
    private static int markerAt(String s, char c) {
        for (int i = 0; i + 8 < s.length(); i++) {
            if (s.charAt(i) != c) continue;
            if (i > 0 && s.charAt(i - 1) != ' ') continue;
            if (s.charAt(i + 1) != ' ') continue;
            boolean digits = true;
            for (int j = i + 2; j < i + 7; j++) {
                if (!Character.isDigit(s.charAt(j))) {
                    digits = false;
                    break;
                }
            }
            if (!digits) continue;
            if (c == '1') {
                char after = s.charAt(i + 7);
                if (!Character.isLetter(after)) continue;   // 1 行：编号后紧跟分类字母 U/S/...
            }
            return i;
        }
        return -1;
    }

    private static Tle parsePair(String name, String l1, String l2) {
        try {
            Tle t = new Tle();
            t.name = name == null ? "" : name.trim();
            t.raw1 = l1;
            t.raw2 = l2;
            t.satnum = parseSatnum(l1.substring(2, 7).trim());

            int yy = Integer.parseInt(l1.substring(18, 20).trim());
            t.epochYear = yy < 57 ? 2000 + yy : 1900 + yy;
            t.epochDay = Double.parseDouble(l1.substring(20, 32).trim());
            t.bstar = parseExp(l1.substring(53, 61));

            t.inclo = Math.toRadians(Double.parseDouble(l2.substring(8, 16).trim()));
            t.nodeo = Math.toRadians(Double.parseDouble(l2.substring(17, 25).trim()));
            t.ecco = Double.parseDouble("0." + l2.substring(26, 33).trim());
            t.argpo = Math.toRadians(Double.parseDouble(l2.substring(34, 42).trim()));
            t.mo = Math.toRadians(Double.parseDouble(l2.substring(43, 51).trim()));
            t.noRevDay = Double.parseDouble(l2.substring(52, 63).trim());

            if (t.name.isEmpty()) t.name = "SAT-" + t.satnum;
            return t;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Alpha-5 编号：CSpOC 从 2023 年起把 10 万以上的目录号写成
     * A0000 / A0470 / E8493 这种形式（首字母 = 10..33，后 4 位是余数）。
     * 不认这个，100470（JAMX01/OBJECT F）这类星会被整条丢掉。
     */
    static int parseSatnum(String s) {
        if (s == null || s.isEmpty()) return 0;
        char c = s.charAt(0);
        if (c >= 'A' && c <= 'Z') {
            int base = (c - 'A' + 10) * 10000;
            return base + Integer.parseInt(s.substring(1));
        }
        if (c >= 'a' && c <= 'z') {
            int base = (c - 'a' + 10) * 10000;
            return base + Integer.parseInt(s.substring(1));
        }
        return Integer.parseInt(s);
    }

    /** 国际编号（2026-195F 这种），同行没填时为 ""。用于跨源判重。 */
    public String objectId() {
        if (raw1.length() < 17) return "";
        return raw1.substring(9, 17).trim();
    }

    /** 还原成 3 行文本（名称+原始 TLE1+TLE2），用于写回存档。 */
    public String toText() {
        if (raw1.isEmpty() || raw2.isEmpty()) return "";
        return name + "\n" + raw1 + "\n" + raw2 + "\n";
    }

    /** " 12345-4" / "-12345-4" / " 00000+0" 这类隐含小数点的指数字段。 */
    private static double parseExp(String s) {
        String f = s.trim();
        if (f.isEmpty()) return 0.0;
        try {
            boolean neg = f.startsWith("-");
            String body = neg ? f.substring(1) : f;
            int ePos = body.lastIndexOf('-');
            int ePos2 = body.lastIndexOf('+');
            int idx = Math.max(ePos, ePos2);
            if (idx <= 0) return Double.parseDouble(f);
            String mant = body.substring(0, idx).trim();
            String exp = body.substring(idx).trim();
            double v = Double.parseDouble("0." + mant) * Math.pow(10.0, Double.parseDouble(exp));
            return neg ? -v : v;
        } catch (Exception e) {
            return 0.0;
        }
    }

    /** 轨道周期（分钟），用于判断是否属于需要深空模型的类型。 */
    public double periodMinutes() {
        return 1440.0 / noRevDay;
    }

    public String displayName() {
        return name;
    }

    @Override
    public String toString() {
        return String.format(Locale.US, "%s #%d", name, satnum);
    }
}