# template-service

Plantilla de los microservicios Java de ShopLab Helpdesk (LAB-103, corregida en LAB-129): Spring Boot 4.x reactivo,
persistencia R2DBC con un esquema propio y Flyway sobre JDBC (ADR-0015, ADR-0041), pipeline de `shoplab-ci` e imagen
firmada.

## Crear un servicio

1. Genera el repositorio desde esta plantilla.
2. Cambia `template-service` por el nombre del servicio en `pom.xml`, `release-please-config.json`,
   `src/main/resources/application.yml` y `.github/workflows/`. Cambia también el nombre de la base en `R2DBC_URL` y
   `POSTGRES_URL` (valores por defecto de `application.yml`) y en `compose.yaml`, y el esquema por defecto en todas las
   apariciones de `${SERVICE_SCHEMA:template}`, junto con la carpeta `db/migration/template`.
3. Añade `DEPLOY_APP_ID` (variable) y `DEPLOY_APP_PRIVATE_KEY` y `RELEASE_PLEASE_TOKEN` (secretos).
4. Tras la primera release, haz público el paquete de la imagen (no es reversible).

## Levantar en local

```bash
GITHUB_TOKEN=... docker compose up --build   # token con read:packages; solo se usa para construir la imagen
```

Arranca PostgreSQL (pgvector) y el servicio, que migra su esquema y queda sano en `http://localhost:8080`. Si los
puertos están ocupados, cámbialos con `SERVICE_PORT` y `POSTGRES_PORT`.

## Persistencia

El servicio lee y escribe por R2DBC, con un pool acotado. JDBC está solo para que Flyway migre al arrancar, antes de que
el pool abra su primera conexión: no hay ningún `DataSource` para el código de la aplicación (ADR-0041).

| Variable | Quién la usa | Valor local por defecto |
| --- | --- | --- |
| `R2DBC_URL` | Aplicación | `r2dbc:postgresql://localhost:5432/shoplab` |
| `POSTGRES_URL` | Solo Flyway | `jdbc:postgresql://localhost:5432/shoplab` |
| `POSTGRES_USER` | R2DBC y Flyway | `shoplab` |
| `POSTGRES_PASSWORD` | R2DBC y Flyway | marcador solo local |
| `SERVICE_SCHEMA` | R2DBC y Flyway | `template` |

Las dos URL no son intercambiables. El `search_path` de la aplicación es el esquema del servicio más `public`, donde
viven los tipos y operadores de las extensiones. El pool se ajusta con el enlace estándar de Spring
(`SPRING_R2DBC_POOL_MAX_SIZE`, etc.).

Ningún bean adquiere una conexión reactiva mientras arranca el servicio: se abriría antes de que Flyway migre y no
conocería lo que la migración crea (por ejemplo, el tipo `vector`).

## Observabilidad

- `/actuator/health` incluye la base (`r2dbc`) y la disponibilidad depende de ella.
- `/actuator/prometheus` publica el pool (`r2dbc_pool_*`).
- Los logs de una petición llevan `requestId` y `traceId`, también en los hilos del driver.
- Cada consulta es un span de la traza de la petición, con el texto SQL y sin los valores de los parámetros. Los spans
  **no se exportan** y hoy no hay interfaz donde verlos. Para exportarlos, define
  `MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT` con la URL OTLP del colector; no declares la propiedad en
  `application.yml`, ni vacía. Se muestrea el 10 % de las peticiones (`management.tracing.sampling.probability`).

## Pruebas de persistencia reactiva

Las pruebas que necesitan la base heredan de `ReactivePersistenceIntegrationTestBase` (`src/test/.../support`). Es el
molde que copian los servicios: la plantilla no publica una librería de pruebas.

- **Un solo PostgreSQL por JVM** (`pgvector/pgvector:0.8.7-pg16`, la imagen de `compose.yaml`). La clase base lo declara
  en un campo estático con `@ServiceConnection(type = {R2dbcConnectionDetails.class, FlywayConnectionDetails.class})`:
  R2DBC y Flyway reciben la conexión, y no hay ningún `DataSource` para la aplicación. No lo declares como bean: Spring
  Boot detiene todo bean `Startable` al destruir un contexto, y el contenedor es de todos los contextos.
- `TestDatabaseConfiguration` conserva `spring.r2dbc.properties` (el `search_path` `<esquema>,public`), que
  `@ServiceConnection` descartaría. Las cotas del pool siguen siendo las de `application.yml`.
- Las pruebas que sobrescriben las URL (una base vacía, una base caída) no heredan de la clase base y usan
  `TestDatabase.register`.

**Patrones de referencia** (`src/test/.../persistence`, sin código de ejemplo en `src/main`):

- `ReactiveAdapterReferenceIntegrationTest` muestra con `StepVerifier` y plazo (`verify(Duration)`) lo que debe probar
  todo adaptador R2DBC: éxito, vacío, error traducido y cancelación de un `Flux` sin fugas de conexión
  (`r2dbc.pool.acquired` vuelve a 0). Solo la clave duplicada (`DuplicateKeyException` o `SQLState` `23505` en la cadena
  de causas) es `BusinessException`; cualquier otro fallo de la base (`NOT NULL` `23502`, SQL técnico) es
  `TechnicalException`. El adaptador no conoce `ResponseEntity`.
- `ReactiveTransactionRollbackIntegrationTest` muestra con `TransactionalOperator` que una escritura múltiple se
  confirma entera o no queda nada, y que la prueba comprueba que la primera escritura ocurrió dentro de la transacción
  antes de fallar. Aísla sus filas con un prefijo propio, porque la base es compartida.
- Un `null` en un `bind` de `DatabaseClient` lanza al instante: se enlaza con `bindNull(nombre, Tipo.class)`.

**BlockHound** vigila toda la suite (se instala una vez por sesión de JUnit con `BlockHoundSessionListener`) y no
tiene ninguna excepción de JDBC ni comodines (`TemplateBlockHoundIntegration`). Su único permiso es la lectura de
`/dev/urandom` del JDK en Linux (`NativePRNG$RandomIO#implNextBytes`), que piden en el bucle de eventos el cliente
SCRAM del driver al autenticar y `UUID.randomUUID` del filtro de correlación; en Windows no ocurre, por eso solo
falla en CI. `BlockHoundJdbcDetectionTest` prueba que una llamada JDBC en un hilo no bloqueante falla con
`BlockingOperationError`. Si otra librería de infraestructura bloquea de verdad, permite solo esa clase y ese método,
con el motivo al lado. Surefire lleva `-XX:+AllowRedefinitionToAddDeleteMethods` junto al agente de JaCoCo.

**ArchUnit**: `ReactivePersistenceArchitectureRules.noJdbcOutsideFlyway()` prohíbe en producción `java.sql`,
`javax.sql`, Spring JDBC (`JdbcTemplate`, `JdbcClient`) y `BlockingCalls`, dependencia o existencia, salvo la
configuración de Flyway (`..flyway..`, `ModuleSchemaMigrator`). Está activa en la plantilla sin excepciones. Un servicio
que convive con JDBC (`shoplab.persistence.mode=jdbc|r2dbc`) usa
`noJdbcOutsideFlyway(List.of("..jdbc..", "..blocking.."), List.of("DatabaseConfig"))`, con sus adaptadores heredados en
un subpaquete `..persistence.jdbc..` para no desproteger los adaptadores R2DBC de `..persistence..`, y cambia a
`noJdbcOutsideFlyway()` al retirar JDBC. `ReactivePersistenceArchitectureTest` se prueba a sí misma con los fixtures
de `architecture/violations`.

## Construir

```bash
./mvnw verify   # necesita Docker y acceso a GitHub Packages (servidor `github-shoplab-contracts` en settings.xml)
GITHUB_TOKEN=... docker build --secret id=github_token,env=GITHUB_TOKEN -t template-service .
```

No lleva autenticación hasta que exista el login (LAB-61).
