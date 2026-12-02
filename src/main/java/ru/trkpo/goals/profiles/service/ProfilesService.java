package ru.trkpo.goals.profiles.service;

import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.trkpo.goals.common.error.ApiException;
import ru.trkpo.goals.common.error.ErrorCode;
import ru.trkpo.goals.profiles.domain.AccountDeletion;
import ru.trkpo.goals.profiles.domain.PublicProfile;
import ru.trkpo.goals.profiles.persistence.ProfileStore;

@Service
public class ProfilesService {

  private final ProfileStore store;

  public ProfilesService(ProfileStore store) {
    this.store = store;
  }

  /**
   * Deletes the account in one transaction: all dependent rows are removed immediately, while the
   * user row is soft-deleted and later purged by the cleanup job. Feed projection signals stay
   * behind so the derived feed can be cleaned within the 24-hour deadline (NF_Data_1).
   */
  @Transactional
  public AccountDeletion deleteAccount(UUID userId) {
    var deletion =
        store.softDeleteUser(userId).orElseThrow(() -> new ApiException(ErrorCode.UNAUTHORIZED));
    store.lockAccountGoals(userId);
    store.insertAccountDeletionSignals(userId);
    store.deleteAccountData(userId);
    return deletion;
  }

  @Transactional(readOnly = true)
  public PublicProfile getPublicProfile(UUID userId) {
    return store
        .findPublicProfile(userId)
        .orElseThrow(() -> new ApiException(ErrorCode.PROFILE_NOT_FOUND));
  }
}
