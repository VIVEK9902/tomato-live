package com.tomato.live.dispatch.service;

import com.tomato.live.actor.model.ActorRole;
import com.tomato.live.auth.model.AuthenticatedActor;
import com.tomato.live.common.error.ApiException;
import com.tomato.live.dispatch.dto.RiderOffersResponse;
import com.tomato.live.dispatch.dto.RiderOffersResponse.OfferItem;
import com.tomato.live.dispatch.repository.OfferRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
public class OfferService {

    private final OfferRepository offerRepository;

    public OfferService(OfferRepository offerRepository) {
        this.offerRepository = offerRepository;
    }

    @Transactional(readOnly = true)
    public RiderOffersResponse getActiveOffers(AuthenticatedActor actor, UUID riderId) {
        if (actor.role() != ActorRole.RIDER || !actor.id().equals(riderId)) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    "RIDER_ACCESS_DENIED",
                    "Only the rider can view their own offers"
            );
        }
        List<OfferItem> items = offerRepository.findActiveOffersForRider(riderId).stream()
                .map(o -> new OfferItem(o.id().toString(), o.orderId().toString()))
                .toList();
        return new RiderOffersResponse(items);
    }
}
