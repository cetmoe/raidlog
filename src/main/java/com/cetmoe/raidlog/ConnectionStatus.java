package com.cetmoe.raidlog;

import javax.annotation.Nullable;
import lombok.Value;

@Value
class ConnectionStatus
{
	enum State
	{
		OFF,
		NOT_SET_UP,
		CHECKING,
		CONNECTED,
		REJECTED,
		UNREACHABLE,
	}

	static final ConnectionStatus OFF = new ConnectionStatus(State.OFF, null, null);
	static final ConnectionStatus NOT_SET_UP = new ConnectionStatus(State.NOT_SET_UP, null, null);

	State state;
	@Nullable
	String username;
	@Nullable
	String detail;
}
