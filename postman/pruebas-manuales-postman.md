# Pruebas manuales con Postman

Importa [la colección](gym-crm-workload.postman_collection.json) con **Import**. Selecciona **No environment** para usar sus propias variables. Para iniciar los servicios, sigue la [guía de arranque](../docs/GUIA-ARRANQUE.md).

En **Variables** de la colección, configura `crm_base_url` con el puerto publicado por Compose. El ejemplo de arranque usa `http://127.0.0.1:28080`. Pon `mode=task2` para Workload o `mode=reports` para Reports. Para las carpetas 02 y 05, guarda la clave administrativa del entorno en `rebuild_key` como valor local. Los registros y los inicios de sesión completan las demás variables. Mantén los JWT y las contraseñas en tu sesión local de Postman.

## Orden recomendado

| Entorno | Carpetas en orden |
| --- | --- |
| Workload con una base nueva | **00 → 01 → 02 → 03 → 04 → 05** |
| Workload con una proyección ya inicializada | **00 → 01 → 03 → 04 → 05** |
| Reports | **00 → 01 → 03 → 04** |
| Caída de ActiveMQ | **06** después de **04** y antes de **05** |
| Workload independiente en `dev` | **07**, con `workload_base_url=http://127.0.0.1:8082` |

Pulsa **Send** en orden y mira el código HTTP, el cuerpo y la pestaña **Test Results**. El caso en frío solo crea a Luz antes del primer snapshot. Crear a Ana antes de la carpeta 02 produciría un conteo distinto de cero. En un runner, agrega una pausa de 500 ms entre peticiones como punto de partida. En una prueba manual, si acaba de confirmarse un cambio y el reporte aún muestra el valor previo, repite solo el **GET** durante unos segundos. Reenviar el **POST** registra otra clase.

El caso feliz registra 45 y 60 minutos el 20 y el 21 de octubre de 2026. Cada ejecución completa crea cuentas nuevas y deja las anteriores en la base local. La carpeta 05 elimina a la Luz de esa ejecución. Para repetir el caso en frío, usa un volumen de prueba nuevo.

## Caída opcional del broker

Usa una topología de prueba que ya tenga el resultado de la carpeta 04. Desde la raíz de CRM, apunta `$config` al archivo del modo activo. Para Reports, usa `data\postman-reports.env`.

```powershell
$config = '.\data\postman-local.env'
$compose = @('compose', '--env-file', $config, '-p', 'gym-postman')
docker @compose stop activemq
```

Con el broker detenido, envía **06.1 a 06.3**. Luego ejecuta lo siguiente, espera a que el broker esté sano y envía **06.4**:

```powershell
docker @compose up -d --wait activemq
```

La clase de noviembre permite observar la recuperación sin cambiar los 105 minutos de octubre. La DLQ, la reentrega de un mismo mensaje y la correlación JMS se verifican con las pruebas indicadas en las [comprobaciones por fase](../docs/messaging-operations.md#phase-checks).

## 00 Diagnóstico

Punto de entrada para ambos modos Docker.

| Petición | Resultado esperado | Si falla |
| --- | --- | --- |
| 00.1 Salud de CRM | 200 y `status: UP`. | Si no conecta, revisa puerto y contenedor. Con 503, revisa MySQL o ActiveMQ. |
| 00.2 Reporte sin JWT | 401 y desafío `Bearer`. | Un 200 indicaría que la ruta perdió la protección. |

## 01 CRM · Preparar a Luz

Ejecuta una vez por escenario. Crea una usuaria descartable.

| Petición | Resultado esperado | Si falla |
| --- | --- | --- |
| 01.1 Registrar a Luz | 201 y credenciales guardadas en variables locales. | Un 400 indica campos inválidos. Un 5xx apunta al arranque o la base de CRM. |
| 01.2 Ingresar como Luz | 200 y JWT guardado para las siguientes peticiones. | Un 401 suele indicar credenciales viejas o un alta fallida. |

## 02 Workload · Arranque en frío

Solo task2 con un volumen nuevo. Necesita el token de Luz y la clave local. En una proyección ya inicializada omite toda esta carpeta.

| Petición | Resultado esperado | Si falla |
| --- | --- | --- |
| 02.1 Consultar antes del primer snapshot | 503 antes de inicializar la proyección. | Un 404 indica que ya existe un snapshot. Confirma `task2` y el volumen. |
| 02.2 Reconstruir sin clave | 403 para la operación administrativa sin clave. | Un 404 sugiere que CRM arrancó en modo Reports. |
| 02.3 Aplicar el snapshot vacío | 200 con `trainers: 0` y `trainings: 0` en un volumen nuevo. | Con 403, revisa `rebuild_key` y el `.env`. Un conteo positivo revela datos previos. |
| 02.4 Consultar después del primer snapshot | 404 para un entrenador inexistente con la proyección lista. | Si sigue en 503, revisa el resultado del snapshot y la salud de Workload. |

## 03 CRM · Agenda y regresión

Ejecuta de arriba abajo. Cada alta de clase agrega minutos.

| Petición | Resultado esperado | Si falla |
| --- | --- | --- |
| 03.1 Registrar a Ana | 201 y credenciales guardadas en variables locales. | Un 400 indica campos inválidos. Un 5xx apunta al arranque o la base de CRM. |
| 03.2 Ingresar como Ana | 200 y JWT guardado para las siguientes peticiones. | Un 401 suele indicar credenciales viejas o un alta fallida. |
| 03.3 Leer el perfil de otra cuenta | 403 cuando Ana intenta leer el perfil de Luz. | Un 401 indica que falta el token de Ana o que caducó. |
| 03.4 Consultar catálogo de entrenamiento | 200 y `YOGA` en el catálogo. | Si falta, revisa la carga inicial del catálogo en CRM. |
| 03.5 Asignar a Ana como entrenadora de Luz | 200 y Ana aparece en las asignaciones. | Un 403 indica que debes usar el token de Luz. |
| 03.6 Leer el perfil de Luz | 200 con el perfil de Luz y Ana como entrenadora. | Si Ana falta, revisa la petición de asignación. |
| 03.7 Rechazar una clase de cero minutos | 400 con `Training duration must be at least 1 minute.` en `detail` y `trainingDuration` en `errors`. | Un 200 indicaría que CRM aceptó una duración de cero. |
| 03.8 Registrar clase de 45 minutos | 200 con 45 minutos y tipo `YOGA`. En task2, `X-Workload-Sync: pending`. | Con 4xx, revisa los usuarios y el JWT. El encabezado indica que el reporte puede tardar en actualizarse. |
| 03.9 Registrar clase de 60 minutos | 200 con 60 minutos y tipo `YOGA`. En task2, `X-Workload-Sync: pending`. | Con 4xx, revisa los usuarios y el JWT. El encabezado indica que el reporte puede tardar en actualizarse. |
| 03.10 Listar la agenda de Luz con filtros | 200 con las dos clases, de 45 y 60 minutos. | Si aparece una clase extra, confirma que no enviaste un alta dos veces. |
| 03.11 Listar la agenda de Ana con filtros | 200 con las dos clases, de 45 y 60 minutos. | Si aparece una clase extra, confirma que no enviaste un alta dos veces. |

## 04 Reportes desde CRM · Ambos modos

Usa Task2 o Reports según la variable mode. Tras un cambio, repite únicamente el GET si la proyección aún está pendiente.

| Petición | Resultado esperado | Si falla |
| --- | --- | --- |
| 04.1 Ver el total de octubre | 200 con 105 minutos. En task2 aparecen 1,75 horas. En Reports el campo de horas se omite. | Si el total tarda, repite el GET. Con 503 persistente, revisa el snapshot y ActiveMQ. |
| 04.2 Ver el año completo | 200 con octubre como único periodo para esta entrenadora de prueba. | Un periodo adicional indica otras clases registradas para la misma fixture. |
| 04.3 Ver un mes vacío | 200 con `periods: []`. | Un 404 indica que la proyección de la entrenadora todavía no existe. |
| 04.4 Rechazar el mes sin año | 400 con un mensaje que pide el año y `year` en `errors`. | Un 200 significa que la validación de filtros dejó de aplicarse. |
| 04.5 Rechazar el mes 13 | 400 con el rango admitido y `month` en `errors`. | Si aparece 401, vuelve a ingresar como Ana. |
| 04.6 Consultar a un entrenador inexistente | 404 con `No workload report was found for this trainer.` | Un 503 apunta al broker o a una proyección que aún no está lista. |
| 04.7 Actualizar el nombre de Ana | 200 y nombre `Ana María`, con el mismo usuario. | Con 403 revisa que el JWT pertenezca a la entrenadora. |
| 04.8 Ver el perfil actualizado en el reporte | 200 con `Ana María` y los mismos 105 minutos. | Si aparece `Ana`, espera el evento. Si los minutos cambian, revisa cómo se aplicó el perfil. |

## 05 Workload · Reconstrucción y baja

Solo task2. Ejecuta después de la agenda y, si hiciste la caída opcional, después de recuperar ActiveMQ. Elimina a Luz y sus sesiones.

| Petición | Resultado esperado | Si falla |
| --- | --- | --- |
| 05.1 Reconstruir con la agenda guardada | 200 con al menos un entrenador y dos entrenamientos en la agenda global. | Si el comando se demora o devuelve 503, revisa Workload y el broker. |
| 05.2 Repetir la reconstrucción sin cambios | 200 con los mismos conteos si nadie modificó la agenda. | Si los conteos difieren, comprueba que no hubo escrituras entre ambas solicitudes. |
| 05.3 Ver el total después de reconstruir | 200 y los mismos 105 minutos y 1,75 horas. | Una diferencia indicaría que el snapshot perdió o duplicó sesiones. |
| 05.4 Eliminar a Luz y cancelar sus clases | 200 con `message: Trainee deleted`. | Con 401, vuelve a ingresar como Luz antes de eliminarla. |
| 05.5 Confirmar la cancelación en el reporte | 200 con cero minutos. El periodo puede quedar en cero o vacío si se reconstruyó después. | Si aún quedan 105 minutos, repite el GET. Si persiste, revisa los eventos de cancelación. |

## 06 Opcional · Caída del broker

Usa un entorno de prueba. Ejecuta tras la carpeta 04 y antes de la 05. Detén ActiveMQ para 06.1 a 06.3 y reinícialo antes de 06.4.

| Petición | Resultado esperado | Si falla |
| --- | --- | --- |
| 06.1 Registrar 45 minutos con ActiveMQ detenido | 200 con 45 minutos en noviembre, aunque el broker esté detenido. | Un 5xx sugiere que la agenda de CRM dependió de ActiveMQ o que CRM quedó indisponible. |
| 06.2 Leer la clase guardada en CRM | 200 con una clase de 45 minutos durante la caída. | Si falta, revisa la respuesta de la petición 06.1. |
| 06.3 Consultar el reporte durante la caída | 503 del reporte mientras ActiveMQ está detenido. | Un 200 indica que el broker aún está disponible o que se consultó otro entorno. |
| 06.4 Confirmar los 45 minutos tras recuperar ActiveMQ | 200 y 45 minutos tras vaciar el pendiente. En task2 también 0,75 horas. | Si sigue en 503, revisa ActiveMQ. Si responde con periodos vacíos, repite solo el GET y revisa el despachador. |

## 07 Opcional · Workload independiente

Solo para gym-workload en dev, en el puerto configurado en workload_base_url.

| Petición | Resultado esperado | Si falla |
| --- | --- | --- |
| 07.1 Salud de Workload local | 200 con `status: UP` en el puerto local 8082. | Si no conecta, verifica que Workload esté levantado en `dev` y que el puerto coincida. |
| 07.2 Comprobar la protección de la API directa | 401 porque la API directa requiere un JWT de servicio. | Si conecta y devuelve 404 sin JWT, revisa el perfil o el puerto que estás usando. |
