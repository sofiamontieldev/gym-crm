# Pruebas manuales con Postman

Importa [la colección](gym-crm-workload.postman_collection.json) con **Import**. Selecciona **No environment** para usar sus propias variables. Para iniciar los servicios, sigue la [guía de arranque](../docs/GUIA-ARRANQUE.md).

En **Variables** de la colección, configura `crm_base_url` con el puerto publicado por Compose. El lanzador usa `http://127.0.0.1:28081` para Workload y `http://127.0.0.1:28082` para Reports. Pon `mode=workload` para Workload o `mode=reports` para Reports. Para las carpetas 02 y 05A, guarda la clave administrativa del entorno en `rebuild_key` como valor local. Los registros y los inicios de sesión completan las demás variables. Mantén los JWT y las contraseñas en tu sesión local de Postman.

## Huella de la colección

SHA-256 de `gym-crm-workload.postman_collection.json` para esta revisión con `mode=workload`.

`F3E144E4B48580F1A185E766D00B93B421417DDBD0C190952F764EA79C3000E3`

Desde la raíz de CRM puedes comprobar la huella con PowerShell.

```powershell
Get-FileHash -Algorithm SHA256 .\postman\gym-crm-workload.postman_collection.json
```

Actualiza esta huella junto con cualquier cambio intencional en el archivo de la colección.

## Orden recomendado

| Entorno | Carpetas en orden |
| --- | --- |
| Workload con una base nueva | **00 → 01 → 02 → 03 → 04 → 05A → 05B** |
| Workload con una proyección ya inicializada | **00 → 01 → 03 → 04 → 05A → 05B** |
| Reports | **00 → 01 → 03 → 04 → 05B** |
| Caída de ActiveMQ | **06** después de **04** y antes de **05B** |
| Workload independiente en `dev` | **07**, con `workload_base_url=http://127.0.0.1:8082` |

Pulsa **Send** en orden y mira el código HTTP, el cuerpo y la pestaña **Test Results**. Para el arranque en frío de Workload, crea a Luz y Sara antes del primer snapshot. Registra a Ana en la carpeta 03 para que el snapshot inicial tenga cero entrenadores y cero clases.

La colección consulta el reporte después de la primera clase, del acumulado, de la actualización de perfil y de la cancelación. Si la proyección tarda, la prueba vuelve a enviar el GET autenticado durante un máximo de 12 segundos. Mira el último resultado en **Test Results**. Reenviar el POST registra otra clase.

La primera clase es de 60 minutos para Luz y la segunda de 45 para Sara. Ambas son en octubre de 2026 y tienen a Ana como entrenadora. Cada ejecución crea cuentas nuevas. La carpeta 05B elimina solo a Sara. Quedan 60 minutos y 1,00 hora en octubre. Para repetir el arranque en frío, usa un proyecto de prueba con volúmenes nuevos.

## Ejecutar Reports con Newman

Con el proyecto `gym-postman-reports` en ejecución, corre desde la raíz de CRM.

```powershell
$collectionDirectory = (Resolve-Path .\postman).Path
$folders = '00 Diagnóstico', '01 CRM · Preparar a Luz y Sara', '03 CRM · Agenda y regresión',
    '04 Reportes desde CRM · Ambos modos', '05B CRM · Cancelación en ambos modos'
$folderArgs = $folders | ForEach-Object { '--folder'; $_ }
docker run --rm --network gym-postman-reports-net `
    --mount "type=bind,source=$collectionDirectory,target=/etc/newman,readonly" `
    postman/newman:6-alpine run /etc/newman/gym-crm-workload.postman_collection.json `
    --env-var 'crm_base_url=http://gym-crm:8080' --env-var 'mode=reports' `
    @folderArgs --timeout-request 5000 --timeout-script 20000
```

## Verificar Workload con Newman

Con el proyecto `gym-postman-workload` recién iniciado y una base nueva, ejecuta el recorrido del snapshot inicial, la agenda y la cancelación. La clave se entrega a Newman por la entrada estándar.

```powershell
$collectionDirectory = (Resolve-Path .\postman).Path
$folders = '00 Diagnóstico', '01 CRM · Preparar a Luz y Sara', '02 Workload · Arranque en frío',
    '03 CRM · Agenda y regresión', '04 Reportes desde CRM · Ambos modos',
    '05A Workload · Reconstrucción', '05B CRM · Cancelación en ambos modos'
$folderArgs = $folders | ForEach-Object { '--folder'; $_ }
$settings = Get-Content -Raw .\data\gym-postman-workload.env | ConvertFrom-StringData
$newmanEnvironment = @{
    name = 'Workload local'
    values = @(@{ key = 'rebuild_key'; value = $settings.WORKLOAD_REBUILD_KEY; enabled = $true })
} | ConvertTo-Json -Depth 4 -Compress
$newmanEnvironment | docker run --rm -i --network gym-postman-workload-net `
    --mount "type=bind,source=$collectionDirectory,target=/etc/newman,readonly" `
    postman/newman:6-alpine run /etc/newman/gym-crm-workload.postman_collection.json `
    --environment /dev/stdin --env-var 'crm_base_url=http://gym-crm-workload:8080' `
    --env-var 'mode=workload' @folderArgs --timeout-request 7000 --timeout-script 22000
```

## Caída opcional del broker

Usa una topología de prueba que ya tenga el resultado de la carpeta 04. Desde la raíz de CRM, usa el proyecto del modo activo. Para Reports, asigna `gym-postman-reports` a `$projectName`.

```powershell
$projectName = 'gym-postman-workload'
$config = ".\data\$projectName.env"
$compose = @('compose', '--env-file', $config, '-p', $projectName)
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

## 01 CRM · Preparar a Luz y Sara

Ejecuta una vez por escenario. Crea dos usuarias de prueba.

| Petición | Resultado esperado | Si falla |
| --- | --- | --- |
| 01.1 Registrar a Luz | 201 y credenciales guardadas en variables locales. | Un 400 indica campos inválidos. Un 5xx apunta al arranque o la base de CRM. |
| 01.2 Ingresar como Luz | 200 y JWT guardado para las siguientes peticiones. | Un 401 suele indicar credenciales viejas o un alta fallida. |
| 01.3 Registrar a Sara | 201 y un usuario distinto al de Luz. | Revisa los campos de registro y la respuesta de CRM. |
| 01.4 Ingresar como Sara | 200 y JWT guardado para consultar su agenda y eliminar su cuenta. | Repite el ingreso con las credenciales de Sara. |

## 02 Workload · Arranque en frío

Solo en modo Workload con un volumen nuevo. Necesita el token de Luz y la clave local. En una proyección ya inicializada omite toda esta carpeta.

| Petición | Resultado esperado | Si falla |
| --- | --- | --- |
| 02.1 Consultar antes del primer snapshot | 503 antes de inicializar la proyección. | Un 404 indica que ya existe un snapshot. Confirma `mode=workload` y el volumen. |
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
| 03.8 Registrar la clase de Luz | 200 con 60 minutos y tipo YOGA. En Workload, X-Workload-Sync indica pending. | Con 4xx, revisa los usuarios y el JWT. |
| 03.9 Ver la primera clase en el reporte | 200 con 60 minutos y 1,00 hora antes de registrar la clase de Sara. En Reports, el alta se refleja sin snapshot. | Si vence la espera, revisa el broker y el consumidor. |
| 03.10 Registrar la clase de Sara | 200 con 45 minutos y tipo YOGA. En Workload, X-Workload-Sync indica pending. | Con 4xx, revisa los usuarios y el JWT. |
| 03.11 Listar la clase de Luz | 200 con solo la clase de 60 minutos. | Confirma el usuario y el token de Luz. |
| 03.12 Listar la clase de Sara | 200 con solo la clase de 45 minutos. | Confirma el usuario y el token de Sara. |
| 03.13 Listar las dos clases de Ana | 200 con las clases de 45 y 60 minutos. | Si aparece una clase extra, revisa si repetiste el alta. |

## 04 Reportes desde CRM · Ambos modos

Usa Workload o Reports según la variable mode. Tras un cambio, repite únicamente el GET si la proyección aún está pendiente.

| Petición | Resultado esperado | Si falla |
| --- | --- | --- |
| 04.1 Ver el total de octubre | 200 con 105 minutos y 1,75 horas en ambos modos. | Si el total tarda, repite el GET. Con 503 persistente, revisa ActiveMQ y, en Workload, el snapshot. |
| 04.2 Ver el año completo | 200 con octubre como único periodo para esta entrenadora de prueba. | Un periodo adicional indica otras clases registradas para la misma fixture. |
| 04.3 Ver un mes vacío | 200 con `periods: []`. | Un 404 indica que la proyección de la entrenadora todavía no existe. |
| 04.4 Rechazar el mes sin año | 400 con un mensaje que pide el año y `year` en `errors`. | Un 200 significa que la validación de filtros dejó de aplicarse. |
| 04.5 Rechazar el mes 13 | 400 con el rango admitido y `month` en `errors`. | Si aparece 401, vuelve a ingresar como Ana. |
| 04.6 Consultar a un entrenador inexistente | 404 con `No workload report was found for this trainer.` | Un 503 apunta al broker o a una proyección que aún no está lista. |
| 04.7 Actualizar el nombre de Ana | 200 y nombre `Ana María`, con el mismo usuario. | Con 403 revisa que el JWT pertenezca a la entrenadora. |
| 04.8 Ver el perfil actualizado en el reporte | 200 con `Ana María` y los mismos 105 minutos. | Si aparece `Ana`, espera el evento. Si los minutos cambian, revisa cómo se aplicó el perfil. |

## 05A Workload · Reconstrucción

Solo en modo Workload. Ejecuta después de la agenda y, si hiciste la caída opcional, con ActiveMQ recuperado.

| Petición | Resultado esperado | Si falla |
| --- | --- | --- |
| 05.1 Reconstruir con la agenda guardada | 200 con al menos un entrenador y dos entrenamientos en la agenda global. | Si el comando se demora o devuelve 503, revisa Workload y el broker. |
| 05.2 Repetir la reconstrucción sin cambios | 200 con los mismos conteos si nadie modificó la agenda. | Si los conteos difieren, comprueba que no hubo escrituras entre ambas solicitudes. |
| 05.3 Ver el total después de reconstruir | 200 y los mismos 105 minutos y 1,75 horas. | Una diferencia indicaría que el snapshot perdió o duplicó sesiones. |

## 05B CRM · Cancelación en ambos modos

Elimina solo a Sara y cancela su clase. Ejecuta con ActiveMQ activo.

| Petición | Resultado esperado | Si falla |
| --- | --- | --- |
| 05.4 Eliminar solo a Sara | 200 con el mensaje Trainee deleted. | Con 401, vuelve a ingresar como Sara antes de eliminarla. |
| 05.5 Confirmar la cancelación en el reporte | 200 con octubre en 60 minutos y 1,00 hora. | Si aún quedan 105 minutos, revisa la espera del GET y los eventos de cancelación. |
| 05.6 Confirmar que Luz conserva su clase | 200 con su clase de 60 minutos. | Confirma que eliminaste a Sara. |

## 06 Opcional · Caída del broker

Usa un entorno de prueba. Ejecuta tras la carpeta 04 y antes de la 05B. Detén ActiveMQ para 06.1 a 06.3 y reinícialo antes de 06.4.

| Petición | Resultado esperado | Si falla |
| --- | --- | --- |
| 06.1 Registrar 45 minutos con ActiveMQ detenido | 200 con 45 minutos en noviembre, aunque el broker esté detenido. | Un 5xx sugiere que la agenda de CRM dependió de ActiveMQ o que CRM quedó indisponible. |
| 06.2 Leer la clase guardada en CRM | 200 con una clase de 45 minutos durante la caída. | Si falta, revisa la respuesta de la petición 06.1. |
| 06.3 Consultar el reporte durante la caída | 503 del reporte mientras ActiveMQ está detenido. | Un 200 indica que el broker aún está disponible o que se consultó otro entorno. |
| 06.4 Confirmar los 45 minutos tras recuperar ActiveMQ | 200 con 45 minutos y 0,75 horas tras vaciar el pendiente. | Si sigue en 503, revisa ActiveMQ. Si responde con periodos vacíos, repite solo el GET y revisa el despachador. |

## 07 Opcional · Workload independiente

Solo para gym-workload en dev, en el puerto configurado en workload_base_url.

| Petición | Resultado esperado | Si falla |
| --- | --- | --- |
| 07.1 Salud de Workload local | 200 con `status: UP` en el puerto local 8082. | Si no conecta, verifica que Workload esté levantado en `dev` y que el puerto coincida. |
| 07.2 Comprobar la protección de la API directa | 401 porque la API directa requiere un JWT de servicio. | Si conecta y devuelve 404 sin JWT, revisa el perfil o el puerto que estás usando. |
