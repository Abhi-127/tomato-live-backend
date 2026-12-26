package com.tomato.tomato_live_backend.auth;

import com.tomato.tomato_live_backend.actor.ActorRole;
import java.util.UUID;

public record AuthPrincipal(UUID actorId, ActorRole role) {}