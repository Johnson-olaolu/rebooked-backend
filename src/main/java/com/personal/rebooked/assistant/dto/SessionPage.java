package com.personal.rebooked.assistant.dto;

import java.util.List;

public record SessionPage(List<SessionView> content, int page, int pageSize, long totalElements, int totalPages) {
}
