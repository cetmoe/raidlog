package com.cetmoe.raidlog;

import java.time.Instant;
import lombok.Value;

@Value
class UploadResult
{
	String raid;
	boolean logged;
	String error;
	Instant at;
}
