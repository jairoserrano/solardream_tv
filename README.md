# SolarDream TV · 2.2.0

Monitor de energía y protector de pantalla para Android TV y Google TV (Android 12 o posterior). Kotlin y Canvas nativos. Las lecturas directas funcionan en la red local sin cuentas. El clima, Home Assistant y la vinculación con SUE Clientes son opcionales.

La versión **2.2.0 (13)** muestra el nombre de la planta, un saludo de bienvenida configurable (manteniendo los datos del cliente fuera de la TV) y el porcentaje de autoconsumo del día. Mantiene el [nuevo icono](play_store_assets/app_icon_512.png) y el [banner de Android TV](play_store_assets/tv_banner_1280x720.png). Consulta el [diseño y configuración del registrador opcional](docs/recorder.md).

[Ficha y ocho capturas de Google Play](play_store_assets/STORE_LISTING.md) · [Privacidad](PRIVACY_POLICY.md)

![Solar Dream en Android TV. La vista Live muestra producción, consumo y excedentes con datos simulados.](play_store_assets/tv_screenshot_1920x1080.jpg)

Al actualizar desde 1.x, el historial de energía anterior no se importa.

## Primer uso

1. Abre Solar Dream desde el lanzador. Pulsa **OK** o **Menú** para configurar la instalación.
2. En **Inversores locales**, busca un dispositivo o escribe de una a cuatro IPv4 privadas separadas por comas. Al seleccionar un resultado de búsqueda se sustituye la lista por ese equipo. Las preferencias tienen prioridad sobre la clave ADB `solardream_dtu_host` y el valor de respaldo `192.168.88.16`.
3. Usa **← / →** para cambiar de vista. El protector automático toma el modo y el tema guardados en la aplicación; no intercepta el mando.
4. En **Clima**, busca una ciudad y confirma la localidad correcta. Para retirar la autorización, elige **Desactivar y borrar ciudad**.

| Vista | Contenido |
| --- | --- |
| Live | Potencia instantánea, dirección del flujo y gráfica del día. |
| Ambient | Fondo según la hora, energía solar diaria y animación de baja frecuencia. |
| Analytics | Curvas de potencia, acumulados, pico, autoconsumo, autosuficiencia y hasta siete resúmenes anteriores. |
| Previsión | Ahorro de hoy y del mes, ayer frente a hoy, autonomía de batería, seis horas de clima y estado de cada equipo. |

Los temas Medianoche e Índigo fijan el fondo. Dinámico cambia con la hora de la TV y, si está habilitado, con el estado meteorológico. La ciudad, los °C, la nubosidad y el estado del cielo proceden de [Open-Meteo](https://open-meteo.com/). Las consultas son independientes de la telemetría. El clima se desactiva de fábrica; no se solicita GPS.

En **Tarifa, instalación y pantalla** configura los kWp, la capacidad útil de batería en kWh, la tarifa de compra por kWh y la moneda. El valor cero desactiva cada estimación correspondiente. Elige una rotación de 15 a 3600 segundos (0 = manual) y la atenuación nocturna. Clima puede adaptar el cielo, incluyendo sol entre amanecer y ocaso, nubes y lluvia. La hora de la previsión es la de la ciudad; el registro de energía sigue la hora de la TV.

## Qué significan los cálculos

- **Previsión:** se toma la radiación horizontal media de [Open-Meteo](https://open-meteo.com/en/docs) de cada hora y se estima kWh = kWp × W/m² ÷ 1000 × 0,80. Se presenta el inicio de la hora, no su fin. Se recomienda la hora completa de mayor radiación disponible en las próximas 24 horas. No modela inclinación, sombras ni límites del inversor.
- **Ahorro:** tarifa actual × kWh de autoconsumo directo observado sin batería. No incluye pagos por exportación, impuestos ni cargos fijos. El mes suma registros disponibles del mes calendario con la tarifa actual. El histórico conserva hasta 31 días anteriores y Analytics presenta los siete registros más recientes.
- **Autonomía:** capacidad útil × fracción de carga ÷ kW de descarga actual. Se omite si falta un dato o la batería no está descargando al menos 5 W. No predice cambios de carga ni pérdidas.
- **Fuentes:** las lecturas en paralelo tienen un límite conjunto de 12 segundos. Si hay una suma parcial se muestra la producción disponible sin atribuirla al total ni calcular el consumo. Se detectan marcas inmóviles de Hoymiles durante tres minutos; los mapas sin reloj no se declaran obsoletos por potencia constante.

## Medición y límites

- Los drivers locales son Hoymiles DTU (10081), Deye/SunSynk (8899 o 502), SolaX y SunSpec (502). Los mapas varían según equipo y firmware. Verifica unidades y dirección con una lectura conocida. Consulta [calibración](docs/calibration.md). La detección automática comprueba Hoymiles y SunSpec. Para SolaX y Deye elige explícitamente el perfil al guardar las IP. El perfil manual es común a las IP configuradas. En Instalación se admiten series Solarman separadas por comas, en orden de IP (0 automático). La escala solar afecta a potencia y no al contador diario. Usa factores de red negativos para invertir el sentido. Cambiar de fuente o de calibración separa el historial.
- El perfil **Deye / SunSynk 1Φ + BMS** lee el [mapa monofásico de dos MPPT](https://github.com/kellerza/sunsynk/blob/main/src/sunsynk/definitions/single_phase.py): red 169, carga 178, nivel 184, FV 186/187 y potencia de batería 190. No usar con mapas trifásicos. Valida signo y escala al cargar y descargar. Con varias baterías no se promedian porcentajes sin conocer las capacidades.
- Para sumar inversores, el primer equipo debe informar el medidor de red de **toda** la instalación. Se suma producción, nunca medidores. Si falla una fuente no se toma la suma parcial como completa. Una consulta nueva comienza cuatro segundos después de terminar la anterior.
- La potencia de red positiva significa exportación. El consumo calculado es producción menos exportación neta más descarga neta de batería. La pantalla identifica el consumo estimado. Sin los datos necesarios se muestra «—» o «n/d».
- La primera muestra no añade energía. Se integran pares de muestras válidas por tiempo real (regla trapezoidal) y se interrumpe el cálculo al desconectarse, cambiar de día, cerrar la sesión o superar 30 s entre lecturas. Los 96 intervalos de 15 minutos sirven para dibujar promedios, no para facturar energía.
- Solar usa el contador diario disponible. SunSpec no convierte la energía de vida en energía diaria. Los valores con **≈** corresponden al tiempo observado, no necesariamente a todo el día. El televisor no registra cuando la app y el protector están cerrados. Los días históricos muestran el último dato disponible, incluso si es parcial.
- El autoconsumo divide la energía solar utilizada directamente por la producción; la autosuficiencia la divide por el consumo. Se usa el mínimo de generación y carga en muestras simultáneas. Se omiten para batería configurada o denominadores nulos. Se presupone que no hay almacenamiento adicional no declarado.
- Cada combinación de fuentes mantiene su propio registro local. Se escribe de forma atómica, aproximadamente cada minuto y al salir. La serie anterior a 2.0 no se mezcla con las nuevas porque carece de identidad de instalación y tiempos de observación.

## Home Assistant y batería

En **OK → Home Assistant y batería**, indica el origen HTTPS (sin ruta, con certificado válido), un token de acceso y los identificadores de entidades `sensor.*`. Usa sensores en W o kW y porcentaje para el nivel. Pulsa **Probar conexión y sensores** para revisar valores, unidades, antigüedad y errores antes de guardar. Los sensores de potencia admiten cinco minutos desde el último reporte y el porcentaje una hora. La aplicación solo lee [estados e historial REST](https://developers.home-assistant.io/docs/api/rest/). El token queda cifrado con Android Keystore.

| Campo | Ejemplo | Convención |
| --- | --- | --- |
| Solar | `sensor.pv_power` | Si se configura, sustituye las lecturas directas. |
| Red | `sensor.grid_power` | Positivo exporta, negativo importa. Requiere solar de Home Assistant. |
| Nivel | `sensor.battery_soc` | 0–100 %. |
| Potencia de batería | `sensor.battery_power` | Positivo descarga, negativo carga. |

Para complementar los inversores directos deja Solar y Red vacíos. Si el signo del sensor es inverso, ajústalo en Instalación. No hay control de carga ni órdenes al inversor. **Desconectar y borrar token** devuelve la app a la fuente local.

### Seguimiento con la TV apagada

La TV no captura con la app y el protector cerrados. Para recuperar un tramo, **Home Assistant o el registrador externo debe haberlo medido**. El contador diario permite conocer el total, pero no reconstruye la curva de potencia. Consulta el [diseño del registrador y los límites de recuperación](docs/recorder.md).

Con sensor solar, marca **Recuperar hoy desde Recorder**. Al iniciar, se consultan las muestras del día en bloques de dos horas. Solo se rellenan cuartos de hora ya cerrados y vacíos. Las pausas mayores a 30 s no se integran y no se estima consumo histórico de baterías. Un Recorder que almacena solo cambios es insuficiente para garantizar cobertura continua. La vista Previsión indica el resultado. También puedes usar el [registrador local Hoymiles](docs/recorder.md) desde un PC o Raspberry Pi y abrir su panel en un móvil. Las consultas no controlan los equipos.

## Desarrollo

JDK 17, Android SDK 36, Gradle Wrapper 8.9. Desde PowerShell:

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
python -B -m unittest discover -s tools -p "test_*.py"
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n dev.jairoserrano.solardream/.MainActivity
```

En Linux/macOS sustituye el wrapper por `bash gradlew`. Para previsualizar sin inversor, añade `--ei demo_scene 1` al último comando (1–8; datos simulados). Cierra y vuelve a abrir desde el lanzador para salir de la demo. En equipos con ajustes de protector ocultos, el componente es `dev.jairoserrano.solardream/dev.jairoserrano.solardream.SolarDreamService`.

Los tests de protocolo utilizan tramas de referencia incluidas en el repositorio y sockets locales. La CI de verificación no requiere credenciales de publicación. Consulta la [lista de publicación](CHECKLIST_PUBLICACION.md) y la [política de privacidad](PRIVACY_POLICY.md).
