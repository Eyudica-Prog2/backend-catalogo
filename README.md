# backend-catalogo

La arquitectura combinada de los dos backends, la propiedad de datos, el contrato HTTP con
`backend-turnos`, la decisión de JWT y el transporte de despliegue están documentados en
[`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md).

Servicio del catálogo de profesionales de Turnos. Mantiene una **copia propia** del catálogo
que publica la catedra, la sincroniza de forma incremental y expone la búsqueda a los demás
servicios y a la app.

Implementación en **inglés** (clases, comentarios, esquema de BD, logs); esta documentación en
español. Los contratos de la catedra (endpoints, campos JSON, `code`, topics) se respetan
literalmente: `INTEGRATION_REFERENCE-v2.md` (§13–§18) y `PROJECT_STATEMENT-v1.md`.

## Arquitectura

Hexagonal con *vertical slicing*: cada slice es un paquete con su modelo de dominio (puro,
sin Spring), sus casos de uso, sus puertos y su infraestructura.

| Slice | Responsabilidad |
|---|---|
| `catalog` | profesionales, categorías, horarios, búsqueda y sincronización |
| `catedra` | cliente HTTP de la catedra, integración técnica y contratos |
| `shared` | validación local de JWT, errores, configuración y salud |

Stack: Java 21, Spring Boot 3.5, PostgreSQL (el esquema lo posee **Flyway**, `ddl-auto: validate`),
Redis y Kafka de la catedra como fuentes externas. Nunca H2/SQLite. La API es stateless y
responde `application/problem+json` en cada error, con un `code` estable.

## Sincronización del catálogo

### Fuentes

- **Snapshot** (API técnica de la catedra): copia completa de las tres colecciones.
- **Redis** (namespace `CATEDRA_REDIS_READ_NAMESPACE`, p. ej. `catedra:sync:*`):
  - `current-version` y `oldest-available-version` → ventana de versiones;
  - `metadata` (Hash) → la misma ventana con `publishedAt`;
  - `professional-categories`, `professionals`, `weekly-schedules` (Hash: campo = id,
    valor = JSON) → estado vigente de cada registro;
  - `changes:{version}` (String JSON) → ids afectados por esa versión, nunca entidades completas.
- **Kafka** (topic `CATEDRA_KAFKA_CATALOG_TOPIC`, grupo `CATEDRA_KAFKA_CONSUMER_GROUP_ID`):
  evento `CatalogUpdated` de `schemaVersion=1` que **solo notifica**: los datos siempre salen
  de Redis o de un snapshot.

### Algoritmo incremental

Se ejecuta en `POST /api/internal/sync/run`, en cada mensaje de Kafka y en cada tick del
scheduler:

1. Se lee la ventana publicada en Redis.
2. Si la versión local no está sincronizada o cae fuera de `[oldestAvailableVersion, currentVersion]`
   → **no se intenta avanzar**: se aplica un snapshot completo (recuperación ante discontinuidad;
   el `changes:{version}` ausente ni siquiera se lee).
3. Si la versión local ya es `current-version` → `ALREADY_CURRENT`.
4. En otro caso se aplican `local+1 … current` **en orden y cada versión en su propia
   transacción**: los cambios de una versión se persisten juntos y recién entonces avanza la
   versión local, de modo que reprocesar la misma versión no altera el resultado.
5. Para cada id afectado se lee el estado vigente del Hash correspondiente y se aplica,
   incluido `enabled=false` como baja lógica.

### Recuperación

- **Kafka entrega al menos una vez**: el `eventId` se guarda en la tabla `processed_event`
  **después** de persistir los efectos; un eventId repetido no repite efectos y confirma su
  offset. Los offsets se confirman con `enable-auto-commit: false` y `ack-mode: record`,
  es decir, solo después de persistir.
- **Scheduler periódico** (`APP_SYNC_SCHEDULER_*`, ver `.env.example`) vuelve a comparar la versión
  local con `current-version` en Redis: si se pierde una notificación, la copia se pone al día
  sola en el próximo tick.
- Diagnóstico auxiliar en `alumnos:{groupId}:diagnostics:last-sync` (versión, instante y
  resultado del último intento). Es **solo auxiliar**: nunca es fuente autoritativa.

### Estados del último intento

`lastSyncResult` puede ser `SNAPSHOT_APPLIED`, `INCREMENTAL_APPLIED`, `ALREADY_CURRENT` o
`FAILED`. Con `FAILED`, `lastError` / `lastErrorAt` describen el intento y la copia local
sigue sirviendo la versión `appliedVersion`.

## Endpoints

| Método | Ruta | Acceso | Respuesta |
|---|---|---|---|
| GET | `/api/internal/health` | público | sonda de vida |
| GET | `/api/sync/status` | `ROLE_DEV` | versión local, ventana (`current`/`oldest`), último resultado y último error |
| POST | `/api/internal/sync/run` | `ROLE_DEV` | aplica ahora las versiones pendientes |
| POST | `/api/internal/sync/force` | `ROLE_DEV` | fuerza un snapshot completo |
| GET | `/api/professionals` | token | búsqueda con filtros (categoría, nombre, estado, disponibilidad) |
| GET | `/api/professionals/{id}` | token | detalle con horarios |
| GET | `/api/professional-categories` | token | categorías vigentes |
| GET | `/api/internal/professionals/{id}` | token | contrato interno consumido por `backend-turnos` |
| GET | `/api/internal/professionals/{id}/weekly-schedules` | token | contrato interno consumido por `backend-turnos` |
| GET | `/api/internal/integration-status` | token | estado de la integración con la catedra |

Todo lo no listado como público queda protegido (**denegar por defecto**). Las rutas de
sincronización requieren `ROLE_DEV`; las demás rutas protegidas requieren `ROLE_USER`. Catálogo
valida localmente la firma HS256, el issuer `backend-turnos`, vencimiento y claims usando el secreto
compartido; no hace una llamada de red a Turnos para cada petición.

### Emisión y validación de JWT

- Registro, login y perfil pertenecen a `backend-turnos`: `POST /api/register`,
  `POST /api/authenticate` y `GET /api/account` deben llamarse en el puerto de Turnos.
- Turnos firma los tokens HS256 con issuer `backend-turnos`; Catálogo valida el JWT localmente en
  el filtro de seguridad usando `APP_JWT_SECRET`, que debe coincidir exactamente en ambos `.env`.
- Catálogo no mantiene las cuentas ni passwords; recibe la identidad y `ROLE_USER` de los claims
  ya verificados. No hay endpoint interno de introspección ni credenciales Basic para este flujo.
- El registro público solo asigna `ROLE_USER`. `ROLE_DEV` se provisiona manualmente para cuentas
  autorizadas; el flujo para hacerlo está documentado en `backend-turnos/docs/JWT_GUIDE.md`.

Las tablas `jhi_user` que creó la migración histórica `V3` en Catálogo quedan sin uso para no
eliminar datos implícitamente. Las cuentas nuevas se guardan en Turnos (`V5`) con hash BCrypt.
Las instalaciones con cuentas anteriores deben migrar `jhi_user` y `jhi_user_authority` a Turnos
antes de cambiar los clientes; no se copian automáticamente ni se deben borrar del backup.
El flujo de firma y validación local está explicado en
[`backend-turnos/docs/JWT_GUIDE.md`](../backend-turnos/docs/JWT_GUIDE.md).

## Configuración

Todo valor sale del entorno: `.env.example` documenta cada variable (`cp .env.example .env`).
Las de esta iteración:

- `APP_JWT_SECRET` (mínimo 32 caracteres, debe coincidir con el valor de Turnos);
- `CATEDRA_REDIS_HOST/PORT/USERNAME/PASSWORD`, `CATEDRA_REDIS_READ_NAMESPACE`,
  `CATEDRA_REDIS_WRITE_NAMESPACE` (namespace privado `alumnos:{groupId}:*`);
- `CATEDRA_KAFKA_BOOTSTRAP_SERVERS`, `CATEDRA_KAFKA_CONSUMER_GROUP_ID`,
  `CATEDRA_KAFKA_CATALOG_TOPIC`;
- `APP_SYNC_SCHEDULER_ENABLED`, `APP_SYNC_SCHEDULER_INITIAL_DELAY_MS`,
  `APP_SYNC_SCHEDULER_FIXED_DELAY_MS`, `APP_SYNC_KAFKA_LISTENER_ENABLED`;
- `CORS_ALLOWED_ORIGINS` (lista separada por comas; vacío = sin acceso cross-origin, por
  defecto seguro para clientes Android).

## Ejecución

```bash
cp .env.example .env   # completar credenciales
docker network create backend-integration  # crear una sola vez para ambos backends
docker compose up --build
```

`docker-compose.yml` levanta PostgreSQL 16 y el servicio. Redis y Kafka pertenecen a la
catedra y no se levantan localmente: sus coordenadas llegan por entorno.
`backend-turnos` comparte la red Docker `backend-integration` y alcanza este servicio por el
DNS `backend-catalogo`; los puertos publicados al host quedan limitados a loopback.

## Pruebas

```bash
./mvnw test
```

- Testcontainers con **PostgreSQL y Redis reales**; sin H2, sin mocks del feed incremental:
  el adaptador de Redis se ejercita contra el contenedor.
- El consumer de Kafka y el scheduler quedan **desactivados** en los tests
  (`app.sync.kafka.listener-enabled=false`, `app.sync.scheduler.enabled=false`) para que nada
  mueva el estado entre dos aserciones: el listener se prueba invocándolo con exactamente el
  cuerpo que entregaría el broker.
- Cobertura de la iteración: aplicación de 2 versiones en orden, idempotencia de una versión
  repetida, discontinuidad (`local=3`, `current=7`, `oldest=4`) → snapshot sin leer
  `changes:4`, evento Kafka duplicado procesado una sola vez, validación local de JWT y
  autorización 401/403.
