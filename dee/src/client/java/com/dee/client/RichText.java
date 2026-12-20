package com.dee.client;

import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.network.chat.contents.PlainTextContents;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * 일반(비고급) 텍스트 입력칸용 서식 모델.
 * 입력칸에 보이는 문자열(줄바꿈은 "\n" 두 글자)과 글자마다 하나씩 대응하는 서식 목록을 같이 들고 있다.
 * 글자를 고치면 {@link #onTextChanged} 가 서식 목록을 맞춰 주고, {@link #toTag} 로 text NBT 를 만든다.
 *
 * - 색 / 볼드 / 기울임 / 밑줄 / 취소선 / 난독화: 툴바로 편집한다.
 * - 폰트 · 그림자색 · 클릭/호버 이벤트 · insertion: 건드리지 않고 그대로 보존한다. ({@link Fmt#extra})
 * - translate: 번역 키 문자열을 일반 글자처럼 보여 주고 고칠 수 있다. 글자마다 "번역 키의 일부"라는 표시({@link Fmt#translate})가 붙어 있고,
 *   저장할 때 같은 키끼리 묶어 {translate:"키"} 로 되돌린다. (with / fallback 은 그대로 보존한다)
 * - keybind / score / selector / nbt 처럼 내용이 평범한 문자열이 아닌 부분: "잠긴 글자"({@link #LOCK}) 한 글자로 보여 주고,
 *   원래 컴포넌트는 그대로 들고 있다가 저장할 때 되돌려 넣는다.
 *   일반 모드에서는 지우거나 고치거나 새로 만들 수 없다. (복사해 붙여넣은 글자도 받지 않는다. 내용은 고급에서만 수정한다)
 */
public final class RichText {
    /**
     * 잠긴 부분을 입력칸에서 대신 보여 주는 글자. 🔒(U+1F512)는 마인크래프트 기본 폰트가 그리지 못하는 영역이라
     * 기본 폰트(유니폰트)가 그리는 BMP 글자를 쓴다. 마음에 안 들면 여기만 바꾸면 된다.
     */
    public static final char LOCK = '\u26BF';

    public enum Flag { BOLD, ITALIC, UNDERLINED, STRIKETHROUGH, OBFUSCATED }

    /**
     * 글자 하나의 서식. color 가 null 이면 기본색.
     * extra: 툴바가 다루지 않는 나머지 스타일(font, shadow_color, 이벤트, insertion)을 그대로 보관한 것.
     * lock: null 이 아니면 이 글자는 "잠긴 글자"이고, 저장할 때 이 컴포넌트(상속받은 스타일이 이미 합쳐져 있음)로 대체된다.
     * translate: 0 이 아니면 이 글자는 번역 키의 일부다. 같은 값을 가진 이어진 글자가 하나의 {translate:"키"} 가 된다.
     * base: 읽어 온 translate 컴포넌트(with / fallback 보존용). 새로 입력한 번역 키는 null.
     */
    public record Fmt(TextColor color, boolean bold, boolean italic, boolean underlined,
                      boolean strikethrough, boolean obfuscated, Style extra, Component lock,
                      int translate, TranslatableContents base) {
        public static final Fmt NONE = new Fmt(null, false, false, false, false, false, Style.EMPTY, null, 0, null);

        static Fmt locked(Component component) {
            return new Fmt(null, false, false, false, false, false, Style.EMPTY, component, 0, null);
        }

        public boolean isLocked() {
            return lock != null;
        }

        public boolean isTranslate() {
            return translate != 0;
        }

        /** 같은 서식의 번역 키 글자로 만든다. group 이 같은 이어진 글자가 하나의 키가 된다. */
        Fmt asTranslate(int group, TranslatableContents source) {
            return new Fmt(color, bold, italic, underlined, strikethrough, obfuscated, extra, null, group, source);
        }

        /** 번역 키 표시만 떼고 평범한 글자로 만든다. (서식은 그대로) */
        Fmt asLiteral() {
            return new Fmt(color, bold, italic, underlined, strikethrough, obfuscated, extra, lock, 0, null);
        }

        /** 툴바가 다루는 서식(색/볼드/기울임/밑줄/취소선/난독화)만 지운다. extra 는 남긴다. */
        public Fmt cleared() {
            return new Fmt(null, false, false, false, false, false, extra, lock, translate, base);
        }

        public boolean has(Flag flag) {
            return switch (flag) {
                case BOLD -> bold;
                case ITALIC -> italic;
                case UNDERLINED -> underlined;
                case STRIKETHROUGH -> strikethrough;
                case OBFUSCATED -> obfuscated;
            };
        }

        public Fmt with(Flag flag, boolean on) {
            return switch (flag) {
                case BOLD -> new Fmt(color, on, italic, underlined, strikethrough, obfuscated, extra, lock, translate, base);
                case ITALIC -> new Fmt(color, bold, on, underlined, strikethrough, obfuscated, extra, lock, translate, base);
                case UNDERLINED -> new Fmt(color, bold, italic, on, strikethrough, obfuscated, extra, lock, translate, base);
                case STRIKETHROUGH -> new Fmt(color, bold, italic, underlined, on, obfuscated, extra, lock, translate, base);
                case OBFUSCATED -> new Fmt(color, bold, italic, underlined, strikethrough, on, extra, lock, translate, base);
            };
        }

        public Fmt withColor(TextColor newColor) {
            return new Fmt(newColor, bold, italic, underlined, strikethrough, obfuscated, extra, lock, translate, base);
        }

        /** text NBT 에 들어갈 스타일. (꺼진 항목은 아예 넣지 않는다) */
        Style style() {
            Style s = extra;
            if (color != null) s = s.withColor(color);
            if (bold) s = s.withBold(true);
            if (italic) s = s.withItalic(true);
            if (underlined) s = s.withUnderlined(true);
            if (strikethrough) s = s.withStrikethrough(true);
            if (obfuscated) s = s.withObfuscated(true);
            return s;
        }

        /**
         * 입력칸 안에서 보여 줄 스타일. 볼드/난독화는 글자 폭이 달라져 커서·선택 영역이 어긋나므로 뺀다.
         * (프리뷰에는 전부 반영된다) 잠긴 글자는 금색. 번역 키 글자도 실제로 출력될 색 그대로 보여 준다.
         */
        Style editorStyle() {
            if (lock != null) return Style.EMPTY.withColor(0xFFAA00);
            Style s = Style.EMPTY;
            if (color != null) s = s.withColor(color);
            if (italic) s = s.withItalic(true);
            if (underlined) s = s.withUnderlined(true);
            if (strikethrough) s = s.withStrikethrough(true);
            return s;
        }
    }

    /** 번역 키 묶음 번호를 새로 받는다. (0 은 "번역 아님") */
    private static int nextGroup = 1;

    private static int newGroup() {
        return nextGroup++;
    }

    /** 입력칸에 보이는 문자열 (줄바꿈 = 백슬래시 + n, 잠긴 부분 = LOCK 한 글자) */
    private final StringBuilder text = new StringBuilder();
    /** text 의 글자마다 하나씩 */
    private final List<Fmt> fmts = new ArrayList<>();
    /** 가장 최근에 지워진 잠긴 컴포넌트들. 잘라내기 → 붙여넣기로 옮길 때 붙여넣은 LOCK 글자에 다시 연결한다. */
    private final LinkedList<Component> stash = new LinkedList<>();
    /** 글자가 하나도 없을 때 켜 둔 번역 키 입력 모드. 다음에 입력하는 글자들이 번역 키가 된다. */
    private boolean pendingTranslate;

    private RichText() {}

    public static RichText plain(String shown) {
        RichText out = new RichText();
        out.text.append(shown);
        out.fmts.addAll(Collections.nCopies(shown.length(), Fmt.NONE));
        return out;
    }

    /** text NBT 를 모델로 읽는다. null 이면 빈 텍스트. 컴포넌트로 읽을 수 없는 값이면 empty. */
    public static Optional<RichText> fromTag(Tag tag) {
        if (tag == null) return Optional.of(new RichText());
        Optional<Component> parsed = ComponentSerialization.CODEC.parse(NbtOps.INSTANCE, tag).result();
        if (parsed.isEmpty()) return Optional.empty();
        RichText out = new RichText();
        out.walk(parsed.get(), Style.EMPTY);
        return Optional.of(out);
    }

    private void walk(Component component, Style parent) {
        Style effective = component.getStyle().applyTo(parent);

        // translate: 키 문자열을 일반 글자처럼 보여 준다. (with / fallback 은 base 로 보존한다)
        if (component.getContents() instanceof TranslatableContents tc) {
            Fmt fmt = styled(effective).asTranslate(newGroup(), tc);
            appendChars(tc.getKey(), fmt);
            for (Component sibling : component.getSiblings()) {
                walk(sibling, effective);
            }
            return;
        }

        // 평범한 문자열이 아닌 부분(keybind, score ...)은 통째로 잠긴 글자 하나로 둔다.
        // 부모에게서 상속받던 스타일은 미리 합쳐 두므로 나중에 어디에 넣어도 똑같이 보인다.
        if (!(component.getContents() instanceof PlainTextContents plain)) {
            MutableComponent baked = component.copy();
            baked.setStyle(effective);
            text.append(LOCK);
            fmts.add(Fmt.locked(baked));
            return;
        }

        appendChars(plain.text(), styled(effective));
        for (Component sibling : component.getSiblings()) {
            walk(sibling, effective);
        }
    }

    /** 툴바가 다루는 6가지를 뺀 나머지 스타일(font, shadow_color, 이벤트 등)은 extra 로 그대로 들고 간다. */
    private static Fmt styled(Style effective) {
        Style rest = effective.withColor((TextColor) null).withBold(null).withItalic(null)
                .withUnderlined(null).withStrikethrough(null).withObfuscated(null);
        return new Fmt(effective.getColor(), effective.isBold(), effective.isItalic(),
                effective.isUnderlined(), effective.isStrikethrough(), effective.isObfuscated(), rest, null, 0, null);
    }

    private void appendChars(String chars, Fmt fmt) {
        for (char c : chars.toCharArray()) {
            if (c == '\n') {
                text.append("\\n");
                fmts.add(fmt);
                fmts.add(fmt);
            } else {
                text.append(c);
                fmts.add(fmt);
            }
        }
    }

    // ---- 조회 ----

    public String text() {
        return text.toString();
    }

    public int length() {
        return text.length();
    }

    public Fmt at(int index) {
        return index >= 0 && index < fmts.size() ? fmts.get(index) : Fmt.NONE;
    }

    public boolean hasLocks() {
        for (Fmt f : fmts) if (f.isLocked()) return true;
        return false;
    }

    /** 잠긴 부분마다 "⚿ {translate:"key"}" 같은 한 줄 설명. (툴팁용) */
    public List<String> lockSummaries() {
        List<String> out = new ArrayList<>();
        for (Fmt f : fmts) {
            if (!f.isLocked()) continue;
            String snbt = ComponentSerialization.CODEC.encodeStart(NbtOps.INSTANCE, f.lock()).result()
                    .map(Tag::toString).orElse("?");
            if (snbt.length() > 60) snbt = snbt.substring(0, 60) + "…";
            out.add(LOCK + " " + snbt);
        }
        return out;
    }

    /** [from, to) 의 (잠기지 않은) 글자가 모두 조건을 만족하는지. 잠긴 글자는 건너뛰고, 대상이 하나도 없으면 false. */
    public boolean all(int from, int to, Predicate<Fmt> predicate) {
        int a = Math.max(0, from);
        int b = Math.min(fmts.size(), to);
        boolean any = false;
        for (int i = a; i < b; i++) {
            Fmt f = fmts.get(i);
            if (f.isLocked()) continue;
            any = true;
            if (!predicate.test(f)) return false;
        }
        return any;
    }

    // ---- 수정 ----

    /**
     * [from, to) 의 서식을 바꾼다. 잠긴 글자는 건드리지 않는다.
     * 번역 키도 지정한 글자만 바뀐다. (서식이 다른 부분은 저장할 때 따로 떨어진 translate 컴포넌트가 된다)
     */
    public void apply(int from, int to, UnaryOperator<Fmt> change) {
        int a = Math.max(0, from);
        int b = Math.min(fmts.size(), to);
        for (int i = a; i < b; i++) {
            Fmt f = fmts.get(i);
            if (!f.isLocked()) fmts.set(i, change.apply(f));
        }
    }

    /**
     * now 로 바꾸면 잠긴 글자가 지워지거나 새로 생기는가. (잠긴 글자는 일반 모드에서 건드릴 수 없다)
     * 앞/뒤에서 같은 부분을 빼고 남은 가운데가 바뀐 부분이다.
     */
    public boolean altersLocks(String now) {
        String old = text.toString();
        if (old.equals(now)) return false;
        int max = Math.min(old.length(), now.length());
        int prefix = 0;
        while (prefix < max && old.charAt(prefix) == now.charAt(prefix)) prefix++;
        int suffix = 0;
        while (suffix < max - prefix
                && old.charAt(old.length() - 1 - suffix) == now.charAt(now.length() - 1 - suffix)) suffix++;
        for (int i = prefix; i < old.length() - suffix; i++) {
            if (fmts.get(i).isLocked()) return true;
        }
        for (int i = prefix; i < now.length() - suffix; i++) {
            if (now.charAt(i) == LOCK) return true;
        }
        return false;
    }

    /**
     * 입력칸의 글자가 바뀌었을 때 서식 목록을 맞춘다.
     * 앞/뒤에서 같은 부분을 빼고 남은 가운데가 바뀐 부분이다.
     * 새로 들어간 글자는 바뀐 자리 바로 앞 글자의 서식을 이어받는다. (맨 앞이면 뒤 글자, 바꿔 쓴 거면 지워진 첫 글자)
     * 잠긴 글자는 서식을 이어주지 않는다. 지워진 잠긴 글자는 보관해 두었다가, 새로 들어온 LOCK 글자(붙여넣기)에 순서대로 다시 연결한다.
     */
    public void onTextChanged(String now) {
        String old = text.toString();
        if (old.equals(now)) return;

        int max = Math.min(old.length(), now.length());
        int prefix = 0;
        while (prefix < max && old.charAt(prefix) == now.charAt(prefix)) prefix++;
        int suffix = 0;
        while (suffix < max - prefix
                && old.charAt(old.length() - 1 - suffix) == now.charAt(now.length() - 1 - suffix)) suffix++;

        int removedEnd = old.length() - suffix;
        int insertedEnd = now.length() - suffix;

        boolean wasTranslateMode = translateMode();
        Fmt inherit = Fmt.NONE;
        if (removedEnd > prefix && !fmts.get(prefix).isLocked()) inherit = fmts.get(prefix);
        else if (prefix > 0 && !fmts.get(prefix - 1).isLocked()) inherit = fmts.get(prefix - 1);
        else if (removedEnd < fmts.size() && !fmts.get(removedEnd).isLocked()) inherit = fmts.get(removedEnd);
        if (wasTranslateMode) {
            // 번역 키 입력 모드: 새 글자는 전부 번역 키가 된다. 이웃이 번역 키면 그 키를 늘리고, 아니면(잠긴 글자 옆, 맨 처음 등) 새 키를 만든다.
            if (!inherit.isTranslate()) inherit = inherit.asTranslate(newGroup(), null);
        } else if (inherit.isTranslate()) {
            // 번역 키가 일부에만 있는 글: 바뀐 자리 양옆이 모두 번역 키일 때(키 한가운데)만 이어받고, 그 밖에는 평범한 글로 쓴다.
            boolean inside = prefix > 0 && removedEnd < fmts.size()
                    && fmts.get(prefix - 1).isTranslate() && fmts.get(removedEnd).isTranslate();
            if (!inside) inherit = inherit.asLiteral();
        }

        List<Component> removedLocks = new ArrayList<>();
        for (int i = prefix; i < removedEnd; i++) {
            if (fmts.get(i).isLocked()) removedLocks.add(fmts.get(i).lock());
        }
        if (!removedLocks.isEmpty()) {
            stash.clear();
            stash.addAll(removedLocks);
        }

        List<Fmt> inserted = new ArrayList<>();
        for (int i = prefix; i < insertedEnd; i++) {
            if (now.charAt(i) == LOCK && !stash.isEmpty()) inserted.add(Fmt.locked(stash.removeFirst()));
            else inserted.add(inherit);
        }

        text.replace(prefix, removedEnd, now.substring(prefix, insertedEnd));
        fmts.subList(prefix, removedEnd).clear();
        fmts.addAll(prefix, inserted);
        if (!hasNonLock()) pendingTranslate = wasTranslateMode; // 일반 글자를 전부 지워도 번역 키 입력 모드는 유지
    }

    // ---- 번역 키 입력 모드 ----

    private boolean hasNonLock() {
        for (Fmt f : fmts) if (!f.isLocked()) return true;
        return false;
    }

    /** 잠기지 않은 글자가 하나라도 있고, 그것이 전부 번역 키에 속하는가. (잠긴 글자는 따지지 않는다) */
    public boolean isWholeTranslate() {
        boolean any = false;
        for (Fmt f : fmts) {
            if (f.isLocked()) continue;
            if (!f.isTranslate()) return false;
            any = true;
        }
        return any;
    }

    /** 번역 키 입력 모드가 켜져 있는가. 일반 글자가 없으면 "다음에 쓰는 글자"에 대한 설정, 아니면 일반 글자가 전부 번역 키인지. */
    public boolean translateMode() {
        return hasNonLock() ? isWholeTranslate() : pendingTranslate;
    }

    /** 일반 글자가 없는 입력칸의 번역 키 입력 모드를 정한다. (글이 있으면 {@link #setTranslateMode} 가 글을 바꾼다) */
    public void setPendingTranslate(boolean on) {
        if (!hasNonLock()) pendingTranslate = on;
    }

    /**
     * 번역 키 입력 모드를 켜거나 끈다. 보이는 글자는 그대로 두고 의미만 바꾼다.
     * 켜면 이미 적어 둔 글도 강제로 번역 키({translate:"글"})가 된다. 서식은 각 덩어리의 첫 글자 것을 따른다.
     * 잠긴 글자(⚿)는 그대로 남고, 그 사이사이의 글이 각각 하나의 번역 키가 된다.
     * 끄면 키 문자열 그대로의 평범한 글이 된다. 일반 글자가 없으면 다음에 입력하는 글자에 적용된다.
     */
    public void setTranslateMode(boolean on) {
        if (!hasNonLock()) {
            pendingTranslate = on;
            return;
        }
        if (on) {
            int i = 0;
            while (i < fmts.size()) {
                if (fmts.get(i).isLocked()) {
                    i++;
                    continue;
                }
                int j = i;
                while (j < fmts.size() && !fmts.get(j).isLocked()) j++;
                // 이미 하나의 번역 키였던 덩어리는 with / fallback 을 그대로 가져간다
                Fmt first = fmts.get(i);
                boolean sameKey = first.isTranslate();
                for (int k = i; k < j && sameKey; k++) sameKey = fmts.get(k).translate() == first.translate();
                Fmt unified = first.asTranslate(sameKey ? first.translate() : newGroup(), sameKey ? first.base() : null);
                for (int k = i; k < j; k++) fmts.set(k, unified);
                i = j;
            }
        } else {
            for (int i = 0; i < fmts.size(); i++) {
                if (!fmts.get(i).isLocked()) fmts.set(i, fmts.get(i).asLiteral());
            }
        }
    }

    // ---- 변환 ----

    /** 같은 서식끼리 묶은 한 덩어리. 줄바꿈은 실제 "\n" 으로 바꿔 둔다. 잠긴 글자는 늘 혼자 한 덩어리(text 는 비어 있음). */
    private record Run(StringBuilder text, Fmt fmt) {
        Component toComponent(boolean keepBase) {
            if (fmt.isLocked()) return fmt.lock();
            if (fmt.isTranslate()) {
                TranslatableContents source = keepBase ? fmt.base() : null;
                MutableComponent translated = source == null
                        ? Component.translatable(text.toString())
                        : Component.translatableWithFallback(text.toString(), source.getFallback(), source.getArgs());
                return translated.withStyle(fmt.style());
            }
            return Component.literal(text.toString()).withStyle(fmt.style());
        }
    }

    /** with / fallback 이 없는 번역 컴포넌트인가. (null 이거나 키만 있는 경우) */
    private static boolean plainBase(TranslatableContents base) {
        return base == null || (base.getFallback() == null && base.getArgs().length == 0);
    }

    /**
     * 이어진 두 글자를 같은 컴포넌트로 합쳐도 되는가.
     * 평범한 글은 서식이 같으면 합친다. 번역 키는 묶음 번호(group)와 상관없이 서식이 같으면 한 키로 합친다.
     * (갈라졌던 조각의 색을 다시 맞추면 {translate:"전체"} 하나로 돌아온다) with / fallback 이 서로 다르면 합치지 않는다.
     */
    private static boolean mergeable(Fmt a, Fmt b) {
        if (a.isLocked() || b.isLocked()) return false;
        if (a.isTranslate() != b.isTranslate()) return false;
        if (!a.isTranslate()) return a.equals(b);
        if (!a.asTranslate(0, null).equals(b.asTranslate(0, null))) return false;
        return plainBase(a.base()) || plainBase(b.base()) || a.base().equals(b.base());
    }

    private List<Run> runs() {
        List<Run> runs = new ArrayList<>();
        int n = text.length();
        int i = 0;
        while (i < n) {
            Fmt fmt = fmts.get(i);
            if (fmt.isLocked()) {
                runs.add(new Run(new StringBuilder(), fmt));
                i++;
                continue;
            }
            char c = text.charAt(i);
            String piece;
            int len;
            if (c == '\\' && i + 1 < n && text.charAt(i + 1) == 'n') {
                piece = "\n";
                len = 2;
            } else {
                piece = String.valueOf(c);
                len = 1;
            }
            Run last = runs.isEmpty() ? null : runs.get(runs.size() - 1);
            if (last != null && mergeable(last.fmt(), fmt)) {
                last.text().append(piece);
                // 합쳐질 때 with / fallback 이 있는 쪽의 서식을 따른다
                if (fmt.isTranslate() && plainBase(last.fmt().base()) && !plainBase(fmt.base())) {
                    runs.set(runs.size() - 1, new Run(last.text(), fmt));
                }
            } else {
                runs.add(new Run(new StringBuilder(piece), fmt));
            }
            i += len;
        }
        return runs;
    }

    /** 서식이 없으면 그냥 문자열 컴포넌트, 한 덩어리면 그 덩어리 하나, 여럿이면 빈 루트 + 덩어리들(extra). */
    public Component toComponent() {
        List<Run> runs = runs();
        if (runs.isEmpty()) return Component.literal("");
        if (runs.size() == 1) return runs.get(0).toComponent(true);
        MutableComponent root = Component.empty();
        // 한 번역 키가 서식 때문에 여러 조각으로 갈라지면 with / fallback 은 첫 조각에만 붙인다
        Set<Integer> seen = new HashSet<>();
        for (Run run : runs) {
            boolean first = !run.fmt().isTranslate() || seen.add(run.fmt().translate());
            root.append(run.toComponent(first));
        }
        return root;
    }

    /** text NBT 로. 서식이 전혀 없으면 예전처럼 StringTag 가 된다. */
    public Tag toTag() {
        Component component = toComponent();
        return ComponentSerialization.CODEC.encodeStart(NbtOps.INSTANCE, component).result()
                .orElseGet(() -> StringTag.valueOf(component.getString()));
    }

    /** EditBox 의 포매터용. shown 은 입력칸에 실제로 보이는 부분이고 offset 은 그 부분이 전체 문자열에서 시작하는 위치. */
    public FormattedCharSequence formatForEditBox(String shown, int offset) {
        List<FormattedCharSequence> parts = new ArrayList<>();
        int i = 0;
        while (i < shown.length()) {
            Fmt fmt = at(offset + i);
            int j = i + 1;
            while (j < shown.length() && at(offset + j).equals(fmt)) j++;
            parts.add(FormattedCharSequence.forward(shown.substring(i, j), fmt.editorStyle()));
            i = j;
        }
        return FormattedCharSequence.composite(parts);
    }
}