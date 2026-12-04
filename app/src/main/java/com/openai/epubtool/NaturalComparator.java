package com.openai.epubtool;

import java.text.Collator;
import java.util.Comparator;
import java.util.Locale;

/** 檔名自然排序：page2 會排在 page10 之前。 */
final class NaturalComparator implements Comparator<String> {
    private final Collator collator = Collator.getInstance(Locale.TRADITIONAL_CHINESE);

    @Override public int compare(String a, String b) {
        int i = 0, j = 0;
        int na = a.length(), nb = b.length();
        while (i < na && j < nb) {
            char ca = a.charAt(i), cb = b.charAt(j);
            if (Character.isDigit(ca) && Character.isDigit(cb)) {
                int si = i, sj = j;
                while (i < na && Character.isDigit(a.charAt(i))) i++;
                while (j < nb && Character.isDigit(b.charAt(j))) j++;
                String da = strip(a.substring(si, i)), db = strip(b.substring(sj, j));
                if (da.length() != db.length()) return da.length() - db.length();
                int c = da.compareTo(db);
                if (c != 0) return c;
            } else {
                int si = i, sj = j;
                while (i < na && !Character.isDigit(a.charAt(i))) i++;
                while (j < nb && !Character.isDigit(b.charAt(j))) j++;
                int c = collator.compare(a.substring(si, i), b.substring(sj, j));
                if (c != 0) return c;
            }
        }
        return (na - i) - (nb - j);
    }

    private static String strip(String s) {
        int k = 0;
        while (k < s.length() - 1 && s.charAt(k) == '0') k++;
        return s.substring(k);
    }
}
