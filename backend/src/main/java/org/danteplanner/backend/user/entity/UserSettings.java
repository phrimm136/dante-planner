package org.danteplanner.backend.user.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

import org.danteplanner.backend.shared.dto.NotificationSetting;
import org.danteplanner.backend.shared.entity.NotificationSettingConverter;

@Entity
@Immutable
@Table(name = "user_settings")
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UserSettings {

    @Id
    @Column(name = "user_id")
    private Long userId;

    @Builder.Default
    @Column(name = "sync_enabled", nullable = false)
    private boolean syncEnabled = false;

    @Builder.Default
    @Column(name = "sync_choice_made", nullable = false)
    private boolean syncChoiceMade = false;

    @Builder.Default
    @Column(name = "notify_comments", nullable = false)
    @Convert(converter = NotificationSettingConverter.class)
    private NotificationSetting notifyComments = NotificationSetting.ON;

    @Builder.Default
    @Column(name = "notify_recommendations", nullable = false)
    @Convert(converter = NotificationSettingConverter.class)
    private NotificationSetting notifyRecommendations = NotificationSetting.ON;

    @Builder.Default
    @Column(name = "notify_new_publications", nullable = false)
    @Convert(converter = NotificationSettingConverter.class)
    private NotificationSetting notifyNewPublications = NotificationSetting.OFF;
}
