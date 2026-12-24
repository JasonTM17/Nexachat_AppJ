package com.nexachat.label.dto;

/** Input for creating a personal conversation label. */
public record CreateLabelRequest(String name, String colorId) {
}
