package com.influencer.payment.core.application.port.out;

import com.influencer.payment.core.domain.model.ViewCompensation;
import com.influencer.payment.core.domain.model.ViewCompensation.Policy;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ViewCompensationLedger {
    Policy registerPolicy(Policy policy);

    void insertIfAbsent(ViewCompensation simulation);

    Optional<ViewCompensation> find(UUID taskId);

    List<ViewCompensation> findByTasks(List<UUID> taskIds);

    Optional<ViewCompensation> lock(UUID taskId);

    void update(ViewCompensation simulation);
}
