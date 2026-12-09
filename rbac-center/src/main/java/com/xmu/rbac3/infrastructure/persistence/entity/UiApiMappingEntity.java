package com.xmu.rbac3.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.util.Objects;

/** 对应 {@code sys_ui_api_mapping} 表。 */
@Entity
@Table(name = "sys_ui_api_mapping")
public class UiApiMappingEntity {

    @Embeddable
    public static class MappingKey implements Serializable {
        @Column(name = "system_id", nullable = false)
        private Long systemId;

        @Column(name = "ui_resource_id", nullable = false)
        private Long uiResourceId;

        @Column(name = "api_operation_id", nullable = false)
        private Long apiOperationId;

        public MappingKey() {}

        public MappingKey(Long systemId, Long uiResourceId, Long apiOperationId) {
            this.systemId = systemId;
            this.uiResourceId = uiResourceId;
            this.apiOperationId = apiOperationId;
        }

        public Long getSystemId() { return systemId; }
        public void setSystemId(Long systemId) { this.systemId = systemId; }
        public Long getUiResourceId() { return uiResourceId; }
        public void setUiResourceId(Long uiResourceId) { this.uiResourceId = uiResourceId; }
        public Long getApiOperationId() { return apiOperationId; }
        public void setApiOperationId(Long apiOperationId) { this.apiOperationId = apiOperationId; }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof MappingKey that)) return false;
            return Objects.equals(systemId, that.systemId)
                    && Objects.equals(uiResourceId, that.uiResourceId)
                    && Objects.equals(apiOperationId, that.apiOperationId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(systemId, uiResourceId, apiOperationId);
        }
    }

    @EmbeddedId
    private MappingKey id;

    public UiApiMappingEntity() {}

    public UiApiMappingEntity(Long systemId, Long uiResourceId, Long apiOperationId) {
        this.id = new MappingKey(systemId, uiResourceId, apiOperationId);
    }

    public MappingKey getId() { return id; }
    public void setId(MappingKey id) { this.id = id; }
}
