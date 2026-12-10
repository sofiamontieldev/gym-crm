# Guía de arranque de Gym CRM, Workload y Reports

Abre Docker Desktop con el motor Linux activo y coloca `gym-crm`, `gym-workload` y `gym-reports` en el mismo directorio. Ejecuta los comandos desde la raíz de `gym-crm`.

## Arrancar en Windows

El lanzador funciona con Windows PowerShell 5.1 y PowerShell 7. Genera un archivo de entorno local en `data/` por modo y conserva sus valores si ya existe.

Ejecuta el comando del modo que quieras probar.

```powershell
# CRM con Workload
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File .\postman\Start-GymPostman.ps1

# CRM con Reports
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File .\postman\Start-GymPostman.ps1 -Mode Reports
```

Comprueba que [Actuator de CRM](http://127.0.0.1:28080/actuator/health) devuelva `200` con `status: UP`. El grupo `gym-postman` en Docker Desktop debe mostrar dos réplicas del servicio elegido. Con una base nueva, `task2` devuelve `503` en reportes hasta aplicar el [snapshot inicial](messaging-operations.md#workload-with-two-consumers). Usa el puerto publicado por el lanzador si aplicas ese procedimiento desde la terminal.

Cuando el entorno esté arriba, continúa con la [guía de pruebas manuales de Postman](../postman/pruebas-manuales-postman.md).

## Usar Docker Compose directamente

Si ya tienes el archivo de entorno del modo elegido, ejecuta su comando. Puedes usar `-PrepareOnly` con el lanzador para generar el archivo sin iniciar los servicios.

```powershell
# CRM con Workload
docker compose --env-file .\data\postman-local.env -p gym-postman --profile task2 up --build -d --wait --scale gym-workload=2 main-task2

# CRM con Reports
docker compose --env-file .\data\postman-reports.env -p gym-postman up --build -d --wait --scale reports=2 main
```

Detén el modo activo antes de cambiar de topología. El comando `down` conserva los volúmenes.

```powershell
# Detener CRM con Workload
docker compose --env-file .\data\postman-local.env -p gym-postman --profile task2 down

# Detener CRM con Reports
docker compose --env-file .\data\postman-reports.env -p gym-postman down
```

## Arranque independiente en `dev`

Usa Java 21 y el comando del README de cada servicio. Estos son los puertos y el alcance del perfil `dev`.

| Proyecto | Puerto | Qué puedes comprobar |
| --- | --- | --- |
| CRM | `8080` | Cuentas y agenda sobre H2. |
| Workload | `8082` | Salud y consultas directas sobre H2 con JWT de servicio. |
| Reports | `8081` | Arranque y salud con MongoDB y ActiveMQ desactivados. |

La guía de operación reúne las [comprobaciones por fase](messaging-operations.md#phase-checks) y los [comandos de pruebas automatizadas](messaging-operations.md#test-commands).
