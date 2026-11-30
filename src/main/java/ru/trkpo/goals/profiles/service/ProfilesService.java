package ru.trkpo.goals.profiles.service;

import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.trkpo.goals.common.error.ApiException;
import ru.trkpo.goals.common.error.ErrorCode;
import ru.trkpo.goals.profiles.domain.PublicProfile;
import ru.trkpo.goals.profiles.persistence.ProfileStore;

@Service
public class ProfilesService {

  private final ProfileStore store;

  public ProfilesService(ProfileStore store) {
    this.store = store;
  }

  @Transactional(readOnly = true)
  public PublicProfile getPublicProfile(UUID userId) {
    return store
        .findPublicProfile(userId)
        .orElseThrow(() -> new ApiException(ErrorCode.PROFILE_NOT_FOUND));
  }
}
