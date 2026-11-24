package com.ishita.tripcoordinatorplatform.repository;

import com.ishita.tripcoordinatorplatform.model.AIMessagePlace;
import java.util.Collection;
import java.util.List;
import org.springframework.data.repository.Repository;

public interface AIMessagePlaceRepository extends Repository<AIMessagePlace, Long> {
    AIMessagePlace saveAndFlush(AIMessagePlace place);

    List<AIMessagePlace> findByMessage_IdInOrderByMessage_IdAscPositionAsc(Collection<Long> messageIds);
}
