# Guía de arranque de Gym CRM, Workload y Reports

Abre Docker Desktop con el motor Linux activo y coloca `gym-crm` y `gym-reports` en el mismo directorio. Para las pruebas de Workload, coloca también `gym-workload` en ese directorio. Ejecuta los comandos desde la raíz de `gym-crm`.

## Arrancar en Windows

El lanzador funciona con Windows PowerShell 5.1 y PowerShell 7. Genera `data/<proyecto>.env` y reutiliza ese archivo en arranques posteriores. Los modos tienen proyectos, redes, volúmenes, etiquetas y puertos propios.

El lanzador arranca Reports como despliegue principal. Usa `-Mode Workload` para probar Workload en su proyecto de compatibilidad.

```powershell
# CRM con Reports
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File .\postman\Start-GymPostman.ps1

# CRM con Workload para pruebas de regresión
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File .\postman\Start-GymPostman.ps1 -Mode Workload
```

| Modo | Proyecto Compose | Servicio CRM | Salud de CRM | Réplicas |
| --- | --- | --- | --- | --- |
| Workload | `gym-postman-workload` | `gym-crm-workload` | [Puerto 28081](http://127.0.0.1:28081/actuator/health) | 2 de `gym-workload` |
| Reports | `gym-postman-reports` | `gym-crm` | [Puerto 28082](http://127.0.0.1:28082/actuator/health) | 2 de `gym-reports` |

Comprueba que Actuator devuelva `200` con `status: UP` y que Docker Desktop muestre las dos réplicas sanas. Con una base nueva, Workload devuelve `503` en reportes hasta aplicar el [snapshot inicial](messaging-operations.md#workload-with-two-consumers). En Reports, la primera clase se proyecta en cuanto se consume su alta.

Para usar otro proyecto, pasa `-ProjectName <nombre>`. Si los puertos predeterminados están ocupados, usa `-PrepareOnly` y elige puertos libres en el archivo generado antes de arrancar. El lanzador verifica la propiedad de las redes y volúmenes y revisa los montajes de cualquier contenedor existente. Para arrancar con volúmenes nuevos, elige otro nombre de proyecto.

Usa `GYM_WORKLOAD_CRM_PORT` para elegir el puerto de CRM en modo Workload. Compose acepta `GYM_TASK2_PORT` como alias para los archivos de entorno anteriores.

Cuando el entorno esté arriba, continúa con la [guía de pruebas manuales de Postman](../postman/pruebas-manuales-postman.md).

## Usar Docker Compose directamente

Si ya tienes el archivo de entorno del modo elegido, ejecuta su comando. Puedes usar `-PrepareOnly` con el lanzador para generar el archivo sin iniciar los servicios.

```powershell
# CRM con Workload
docker compose --env-file .\data\gym-postman-workload.env -p gym-postman-workload -f compose.yaml -f compose.workload.yaml --profile workload up --build -d --wait --scale gym-workload=2 gym-crm-workload

# CRM con Reports
docker compose --env-file .\data\gym-postman-reports.env -p gym-postman-reports up --build -d --wait --scale gym-reports=2 gym-crm
```

Puedes detener cada proyecto por separado. El comando `down` conserva sus volúmenes.

```powershell
# Detener CRM con Workload
docker compose --env-file .\data\gym-postman-workload.env -p gym-postman-workload -f compose.yaml -f compose.workload.yaml --profile workload down

# Detener CRM con Reports
docker compose --env-file .\data\gym-postman-reports.env -p gym-postman-reports down
```

## Arranque independiente en `dev`

Usa Java 21 y el comando del README de cada servicio. Estos son los puertos y el alcance del perfil `dev`.

| Proyecto | Puerto | Qué puedes comprobar |
| --- | --- | --- |
| CRM | `8080` | Cuentas y agenda sobre H2. |
| Workload | `8082` | Salud y consultas directas sobre H2 con JWT de servicio. |
| Reports | `8081` | Arranque y salud con MongoDB y ActiveMQ desactivados. |

La guía de operación reúne las [comprobaciones por fase](messaging-operations.md#phase-checks) y los [comandos de pruebas automatizadas](messaging-operations.md#test-commands).
