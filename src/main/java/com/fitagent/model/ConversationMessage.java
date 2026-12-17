package com.fitagent.model;

public record ConversationMessage(long id, String role, String content, String timestamp) {}
