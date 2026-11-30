package com.mtg.mtgwalletbe.security.api.response;

/** Whose sessions the link ended, so a browser signed in to that account drops its own (the link doesn't tell it). */
public record CancelLinkResponse(String username) {
}
