# Publicación de SolarDream TV 2.0.0 (7)

1. Verificar que las credenciales de firma no estén expuestas. Rotar contraseñas expuestas y actualizar los secretos del entorno de publicación. No incluir claves, tokens ni contraseñas en Git.
2. Ejecutar pruebas, lint y compilación desde un checkout limpio con JDK 17 y SDK 36. Verificar la versión, el certificado y el paquete dev.jairoserrano.solardream.
3. En una TV probar el mando, el protector, la restauración de ajustes, desconexión, reinicio, medianoche y rotación, atenuación y retención de 31 días. Contrastar medidor, signos y escalas con los equipos reales.
4. Probar Home Assistant con certificado válido, unidades W/kW, batería y pérdida de sensores. Validar Recorder, reinicio del registrador y deduplicación; contrastar Previsión con la zona horaria elegida. Con clima desactivado no debe haber solicitudes meteorológicas. Comprobar ciudad homónima, error de red y desactivación.
5. Actualizar las capturas anteriores, revisar la ficha y la política de privacidad. Confirmar condiciones de uso de Open-Meteo para el tipo de distribución.
6. Generar el AAB con la configuración segura de firma. Validar en la pista interna antes de promover manualmente a producción. No publicar si falla algún control.
