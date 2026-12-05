package org.danteplanner.backend.shared.entity;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

import org.jspecify.annotations.Nullable;

import org.danteplanner.backend.shared.dto.NotificationSetting;

@Converter
public class NotificationSettingConverter implements AttributeConverter<NotificationSetting, Boolean> {

    @Override
    public @Nullable Boolean convertToDatabaseColumn(@Nullable NotificationSetting attribute) {
        return attribute == null ? null : attribute == NotificationSetting.ON;
    }

    @Override
    public @Nullable NotificationSetting convertToEntityAttribute(@Nullable Boolean dbData) {
        if (dbData == null) {
            return null;
        }
        return dbData ? NotificationSetting.ON : NotificationSetting.OFF;
    }
}
