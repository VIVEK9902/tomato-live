package com.tomato.live.dispatch.service;

import com.tomato.live.dispatch.config.DispatchProperties;
import com.tomato.live.dispatch.model.DispatchJob;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.ExecutorService;

@Component
public class DispatchWorker {

    private static final Logger log = LoggerFactory.getLogger(DispatchWorker.class);

    private final DispatchProperties properties;
    private final DispatchService dispatchService;
    private final ExecutorService executorService;

    public DispatchWorker(
            DispatchProperties properties,
            DispatchService dispatchService,
            @Qualifier("dispatchWorkerExecutor") ExecutorService executorService
    ) {
        this.properties = properties;
        this.dispatchService = dispatchService;
        this.executorService = executorService;
    }

    @Scheduled(fixedDelayString = "${tomato.dispatch.poll-interval-ms:250}")
    public void pollAndDispatch() {
        if (!properties.enabled()) {
            return;
        }
        try {
            List<DispatchJob> claimed = dispatchService.claimDueJobs(properties.batchSize());
            for (DispatchJob job : claimed) {
                executorService.submit(() -> dispatchService.processClaimedJob(job));
            }
        } catch (Exception ex) {
            log.warn("Dispatch poll skipped due to error: {}", ex.getClass().getSimpleName());
        }
    }
}
