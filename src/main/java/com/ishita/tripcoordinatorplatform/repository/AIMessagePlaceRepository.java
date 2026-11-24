package com.ishita.tripcoordinatorplatform.repository;

import com.ishita.tripcoordinatorplatform.model.AIMessagePlace;
import org.springframework.data.repository.Repository;
import java.util.*;

public interface AIMessagePlaceRepository extends Repository<AIMessagePlace,Long> {
    AIMessagePlace saveAndFlush(AIMessagePlace place);
    List<AIMessagePlace> findByMessage_IdInOrderByMessage_IdAscPositionAsc(Collection<Long> messageIds);
}
