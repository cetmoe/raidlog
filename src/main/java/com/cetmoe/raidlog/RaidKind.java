package com.cetmoe.raidlog;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum RaidKind
{
	COX("cox", "Chambers of Xeric"),
	TOB("tob", "Theatre of Blood"),
	TOA("toa", "Tombs of Amascut"),
	TFA("tfa", "The Fractured Archive");

	private final String apiName;
	private final String displayName;
}
