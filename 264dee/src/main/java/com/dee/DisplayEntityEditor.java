package com.dee;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 모드 공용 상수와 로거. (엔트리포인트가 아니다. 엔트리포인트는 fabric.mod.json 참고) */
public final class DisplayEntityEditor {
	private DisplayEntityEditor() {}

	public static final String MOD_ID = "dee";

	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);
}
