# Diseño del registrador de SolarDream TV

**La TV no captura lecturas cuando la aplicación y el protector están cerrados.** Para consultar después lo ocurrido, hace falta que otro equipo haya registrado las muestras en ese momento. Si el inversor o la DTU no responden, nadie puede recuperar esos intervalos a partir de una lectura instantánea posterior.

| Situación | Captura disponible | Al volver a encender la TV |
| --- | --- | --- |
| TV conectada directamente a la DTU, sin registrador | Solo mientras SolarDream está activo | Continúa desde la nueva lectura. Si el equipo informa el contador diario, se muestra el acumulado, sin reconstruir la curva. |
| Home Assistant con Recorder activo | Depende de los sensores y del historial del servidor | Puede importar muestras de hoy si se habilitó la recuperación. |
| Registrador Hoymiles en PC o Raspberry Pi | Mientras el proceso siga activo y reciba datos válidos de la DTU | Puede importar muestras de hoy y consultar el panel web. |
| DTU inaccesible o datos antiguos | El registrador omite las lecturas inválidas | Quedan huecos; no se sustituyen por ceros. |

## Arquitectura

El registrador es un proceso independiente y opcional. El APK no lo instala. Si ya tienes Home Assistant registrando los sensores, puedes usarlo directamente sin ejecutar este proceso.

```mermaid
flowchart LR
    D["DTU Hoymiles"] -->|"TCP 10081"| R["Captura y validación"]
    R -->|"Muestras válidas"| B[("SQLite")]
    B --> A["API de lectura"]
    A --> P["Proxy HTTPS"]
    P --> T["SolarDream TV"]
    P --> W["Panel web"]
```

El proceso consulta una DTU por instalación, valida la longitud y el CRC de cada trama y reúne las páginas de una misma lectura. Espera dos segundos entre páginas y diez segundos después de cada ciclo, por lo que el período real depende de la respuesta del equipo. Un fallo de conexión, una trama inválida o una marca de tiempo de la DTU que no avanza durante tres minutos interrumpe el registro hasta que vuelvan datos válidos. Una potencia constante por sí sola no indica desconexión.

### Datos y consultas

La tabla `samples` contiene `ts` (segundos Unix del registrador, clave primaria), `pv` (producción en W) y `net` (intercambio en W: positivo exporta, negativo importa, nulo si falta el medidor). No almacena el token ni estima una batería. La retención de 31 días en SQLite es independiente de las ventanas que consultan los clientes.

| Lectura HTTP GET | Consumidor | Resultado |
| --- | --- | --- |
| `/api/states/sensor.pv_power` | TV | Última producción y hora de lectura. |
| `/api/states/sensor.grid_power` | TV | Último intercambio; 404 si falta el dato. |
| `/api/history/period/{inicio}` | TV | Muestras desde inicio inclusivo hasta `end_time` exclusivo en tramos de hasta dos horas. `filter_entity_id` indica los sensores. |
| `/live` | Navegador | Última lectura y curva de producción de las últimas 24 horas. |

Solo la página de acceso se sirve sin token. Las consultas de datos requieren `Authorization: Bearer`. El registrador escucha en la interfaz local del equipo. El proxy permite acceder por HTTPS desde otros dispositivos de la red privada. No hay comandos de escritura en el inversor.

### Qué recupera la TV

Al iniciar una sesión con recuperación habilitada, SolarDream consulta **desde la medianoche local de la TV hasta ese momento**. Solo incorpora muestras en períodos de 15 minutos ya cerrados y completamente vacíos. Conserva las mediciones locales, no rellena tramos incompletos ni descarga los 31 días de SQLite. Para integrar energía necesita pares de muestras separados por un máximo de 30 segundos. Cuando hay batería configurada, no estima el consumo histórico a partir de solar y red solamente.

Por ejemplo, si la TV estuvo apagada de 09:05 a 10:20, con datos locales hasta las 09:05, se pueden recuperar los intervalos entre las 09:15 y las 10:15. El intervalo de las 09:00 se conserva como estaba y el de las 10:15 sigue abierto. Repetir la recuperación no suma otra vez los mismos intervalos.

La consulta del historial interno de la DTU o de S-Miles Cloud queda como línea de investigación. Esta versión no depende de que exista ese historial.

## Configuración

### Home Assistant

Si ya registras tus sensores de potencia, habilita **Recuperar hoy desde Recorder** al probar los sensores en SolarDream. El servidor debe autorizar las consultas de estados e historial. La aplicación solicita solo solar y red para la recuperación. Si los registros se guardan con poca frecuencia, la curva puede mostrar más puntos de los que se pueden integrar. SolarDream no supone potencia constante entre muestras separadas más de 30 segundos.

### Registrador Hoymiles opcional

Instala Python 3.10 o superior en un equipo de confianza siempre encendido. Los archivos [solar_bridge.py](../tools/solar_bridge.py) y [monitor.html](../tools/monitor.html) deben estar juntos. No requiere bibliotecas de terceros. Usa una DTU Hoymiles accesible por TCP 10081. No dupliques las consultas directas de varios clientes a una misma DTU.

1. Genera un token aleatorio de al menos 32 caracteres ASCII sin espacios. Guárdalo en el gestor de secretos del equipo y pásalo al proceso en la variable de entorno `SOLARDREAM_TOKEN`. No uses el token de Home Assistant. Cada cliente con el token puede leer las mediciones.
2. Desde la raíz del proyecto, ejecuta el registrador sustituyendo la IP y la ruta por tus datos. Guarda la base de datos fuera del repositorio en un directorio privado existente.

   ```sh
   python3 tools/solar_bridge.py 192.168.1.30 --db /var/lib/solardream/sitio.sqlite
   ```

3. Prueba el panel en el mismo equipo en `http://127.0.0.1:8765/`. Para acceso desde móvil, TV o tablet, configura en ese equipo un proxy inverso HTTPS de tu red privada con un certificado válido para los clientes. Reenvía la cabecera Authorization. Ejemplo con Caddy si ya tienes certificado y clave:

   ```caddyfile
   energia.example.org {
       tls /ruta/certificado.pem /ruta/clave.pem
       reverse_proxy 127.0.0.1:8765
   }
   ```

4. Abre el origen HTTPS en el navegador. Introduce el token en el formulario. El panel muestra las últimas 24 horas, sin guardar el token en el almacenamiento del navegador. Al cerrar la pestaña se pierde la sesión. La gráfica omite las pausas. La estimación de casa asume que no hay batería y usa los factores predeterminados de Hoymiles.
5. En la TV abre **Home Assistant y batería**. Introduce el mismo origen HTTPS y el token del registrador, `sensor.pv_power` y, si tienes medidor, `sensor.grid_power`. Deja los campos de batería vacíos. Activa la recuperación y pulsa **Probar conexión y sensores → Guardar**. El servicio implementa solo las lecturas compatibles que SolarDream necesita, no es un servidor Home Assistant completo.
6. Configura el inicio automático del proceso con el sistema del equipo si quieres que se reanude tras reinicios. Cada ciclo espera diez segundos después de leer las páginas. SQLite conserva hasta 31 días y purga al recibir nuevas muestras. Si cambias de instalación, usa otra base de datos. Para borrar los datos detén el proceso y elimina su base desde ese equipo.

## Comprobación

- Compara una lectura a pleno sol y otra sin generación con la DTU. La escala predeterminada es 0,1 W por unidad FV y 10 W por unidad de medidor; positivo exporta. Los factores de la TV no modifican el panel web.
- Cierra SolarDream durante al menos un cuarto de hora completo. Al volver a abrirlo revisa **Previsión**. Debe aparecer el número de muestras recuperadas y un tramo en Analytics. Vuelve a abrirlo: la misma cubeta no debe volver a sumarse.
- Si faltan datos revisa el reloj del registrador, DNS, certificado, acceso al historial y frecuencia de muestreo. Al perder la DTU o congelarse su marca temporal, el registrador interrumpe la captura y no inventa medidas.
