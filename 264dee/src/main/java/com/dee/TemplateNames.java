package com.dee;

import java.util.ArrayList;
import java.util.List;

/**
 * 템플릿 이름 규칙. 폴더는 "폴더/이름" 처럼 한 단계만 쓴다. (JUnit 으로 검증하려고 마인크래프트와 분리했다)
 */
public final class TemplateNames {
    private TemplateNames() {}

    /** 한 부분(폴더 또는 이름)의 최대 길이 */
    public static final int MAX_PART = 60;

    /** 파일 이름 한 부분을 정리한다. 비면 null. */
    static String sanitizePart(String raw) {
        String s = raw.trim().replaceAll("[:*?\"<>|\\p{Cntrl}]", "_");
        while (s.startsWith(".")) s = s.substring(1);
        if (s.length() > MAX_PART) s = s.substring(0, MAX_PART);
        s = s.trim();
        return s.isEmpty() ? null : s;
    }

    /**
     * 입력한 이름을 저장 이름으로 정리한다. '/' 와 '\\' 는 폴더 구분이다.
     * 두 단계를 넘으면 첫 부분이 폴더, 나머지는 '_' 로 이어 붙인 이름이 된다. 쓸 수 있는 글자가 없으면 null.
     */
    public static String sanitize(String raw) {
        if (raw == null) return null;
        List<String> parts = new ArrayList<>();
        for (String piece : raw.split("[/\\\\]")) {
            String part = sanitizePart(piece);
            if (part != null) parts.add(part);
        }
        if (parts.isEmpty()) return null;
        if (parts.size() == 1) return parts.get(0);
        String folder = parts.get(0);
        String name = String.join("_", parts.subList(1, parts.size()));
        if (name.length() > MAX_PART) name = name.substring(0, MAX_PART);
        return folder + "/" + name;
    }
}
