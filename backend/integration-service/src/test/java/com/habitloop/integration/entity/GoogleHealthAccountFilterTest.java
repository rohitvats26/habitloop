package com.habitloop.integration.entity;

import org.hibernate.annotations.Filter;
import org.hibernate.annotations.FilterDef;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Guards the multi-tenancy wiring: {@code TenantFilterAspect} enables a Hibernate filter named
 * {@code tenantFilter} on every JWT-authenticated integration-service call, so some mapped entity must
 * declare that filter. {@link GoogleHealthAccount} is the service's only JPA entity, so it owns the
 * declaration — without it, every authenticated call fails with {@code UnknownFilterException}.
 */
class GoogleHealthAccountFilterTest {

    @Test
    void declaresTenantFilterSoTheAspectCanEnableIt() {
        FilterDef def = GoogleHealthAccount.class.getAnnotation(FilterDef.class);
        Filter filter = GoogleHealthAccount.class.getAnnotation(Filter.class);

        assertThat(def).as("@FilterDef present").isNotNull();
        assertThat(def.name()).isEqualTo("tenantFilter");
        assertThat(filter).as("@Filter present").isNotNull();
        assertThat(filter.name()).isEqualTo("tenantFilter");
        assertThat(filter.condition()).contains("tenant_id");
    }
}
