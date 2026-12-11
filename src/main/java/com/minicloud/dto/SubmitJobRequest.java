package com.minicloud.dto;

import java.util.List;

public record SubmitJobRequest(
        String jobType,
        String priority,
        Long fileId,
        List<Double> values,
        List<Long> fileIds,
        String pageSize,
        String orientation
) {

    public SubmitJobRequest(
            String jobType,
            String priority,
            Long fileId,
            List<Double> values) {
        this(jobType, priority, fileId, values, null, null, null);
    }
}
