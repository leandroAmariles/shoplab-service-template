package com.shoplab.template.shared.config;

import com.shoplab.template.shared.filter.CorrelationFilter;
import io.micrometer.context.ContextRegistry;
import io.micrometer.context.integration.Slf4jThreadLocalAccessor;
import jakarta.annotation.PostConstruct;
import org.springframework.context.annotation.Configuration;

/**
 * Copia al MDC del hilo que ejecute cada operador el {@code requestId} que {@link CorrelationFilter} deja en el
 * contexto de Reactor, también en los hilos del driver de la base (necesita
 * {@code spring.reactor.context-propagation=auto}).
 */
@Configuration
public class ReactorContextConfig {

    @PostConstruct
    public void registerMdcAccessor() {
        ContextRegistry.getInstance()
                .registerThreadLocalAccessor(new Slf4jThreadLocalAccessor(CorrelationFilter.MDC_REQUEST_ID_KEY));
    }
}
