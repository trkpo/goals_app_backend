package ru.trkpo.goals.profiles.web;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.trkpo.goals.profiles.domain.PublicProfile;
import ru.trkpo.goals.profiles.service.ProfilesService;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

@RestController
@RequestMapping("/api/v1/profiles")
class ProfilesController {

  private final ProfilesService profiles;

  ProfilesController(ProfilesService profiles) {
    this.profiles = profiles;
  }

  @GetMapping("/{userId}")
  PublicProfileResponse get(@PathVariable UUID userId) {
    return PublicProfileResponse.from(profiles.getPublicProfile(userId));
  }

  @JsonNaming(SnakeCaseStrategy.class)
  record PublicProfileResponse(
      UUID userId,
      String nickname,
      @Nullable String avatarId,
      Instant registeredAt,
      PublicStats stats) {

    static PublicProfileResponse from(PublicProfile profile) {
      return new PublicProfileResponse(
          profile.userId(),
          profile.nickname(),
          profile.avatarId(),
          profile.registeredAt(),
          new PublicStats(profile.goalsCreated(), profile.resultsPublished()));
    }
  }

  @JsonNaming(SnakeCaseStrategy.class)
  record PublicStats(int goalsCreated, int resultsPublished) {}
}
