package com.payflow.payment.monitoring;

import io.micrometer.common.KeyValues;
import org.springframework.http.server.observation.DefaultServerRequestObservationConvention;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.stereotype.Component;

@Component
public class HttpMetricsConvention extends DefaultServerRequestObservationConvention {

    @Override
    public KeyValues getLowCardinalityKeyValues(ServerRequestObservationContext context) {
        // Security may reject a request before Spring MVC resolves a route template.
        String path = context.getCarrier().getRequestURI();
        String traffic = path.startsWith("/api/v1/") ? "api" : "other";
        return super.getLowCardinalityKeyValues(context).and("traffic", traffic);
    }
}
