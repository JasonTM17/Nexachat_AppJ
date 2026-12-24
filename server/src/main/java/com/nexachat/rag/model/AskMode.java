package com.nexachat.rag.model;

/** How the ask endpoint produced its answer. */
public enum AskMode {
    CACHE,
    NOT_FOUND,
    EXTRACTIVE,
    LLM
}
