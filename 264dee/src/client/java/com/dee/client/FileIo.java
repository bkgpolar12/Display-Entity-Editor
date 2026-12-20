package com.dee.client;

import com.dee.DisplayEntityEditor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** 설정/템플릿 파일 저장 도우미. 임시 파일에 먼저 쓰고 옮겨서, 쓰는 도중 꺼져도 기존 파일이 깨지지 않는다. */
final class FileIo {
    private FileIo() {}

    /** 줄 목록을 UTF-8 로 저장한다. 실패하면 로그를 남기고 false. */
    static boolean writeLines(Path target, Iterable<? extends CharSequence> lines) {
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        try {
            Path parent = target.getParent();
            if (parent != null) Files.createDirectories(parent);
            Files.write(tmp, lines, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException e) {
            DisplayEntityEditor.LOGGER.warn("Failed to write {}", target, e);
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // 임시 파일 정리는 실패해도 괜찮다
            }
            return false;
        }
    }
}
