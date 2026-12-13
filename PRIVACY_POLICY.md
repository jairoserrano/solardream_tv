# Privacidad de SolarDream TV 2.0

Actualización: 13 de diciembre de 2026 · Jairo Serrano

## Funcionamiento local

El modo predeterminado consulta inversores de la red local mediante TCP (Hoymiles, SolaX, Deye, SunSynk y SunSpec). La búsqueda de equipos se inicia desde el menú. No se requiere cuenta de SolarDream. La app no incluye anuncios ni servicios de analítica, y no envía lecturas a un servidor del desarrollador.

## Datos en el televisor

SolarDream guarda la configuración de los inversores, la calibración, tarifa, capacidad y preferencias de visualización, las mediciones agregadas del día y hasta 31 resúmenes anteriores por instalación. Al volver a consultar una instalación se descartan los días más antiguos. Los registros de instalaciones inactivas pueden permanecer en el televisor hasta volver a seleccionarlas o borrar los datos de la app. El historial anterior a 2.0 no se importa. Se excluyen preferencias y archivos de la copia de seguridad y la transferencia de dispositivos.

## Clima opcional

Al buscar una localidad, SolarDream envía el texto de búsqueda y el idioma a Open-Meteo. Al elegirla, guarda el nombre y sus coordenadas y consulta las condiciones meteorológicas y previsiones al iniciar la vista y cada 15 minutos mientras está activa. El proveedor recibe la IP de conexión como parte de la solicitud. No se usa GPS ni se envían datos energéticos al proveedor. Datos meteorológicos de Open-Meteo y búsqueda de localidades basada en GeoNames. Consulta https://open-meteo.com/en/terms y https://open-meteo.com/en/license. En Clima puedes desactivar la función y borrar la ciudad.

## Home Assistant opcional

El usuario elige el servidor HTTPS y los sensores. La app consulta esas entidades con el token proporcionado. Si activas la recuperación de historial, también consulta registros de producción y red del día actual. El registrador externo opcional para Hoymiles conserva muestras en el equipo donde lo ejecutes durante 31 días de funcionamiento y sirve un panel con token. Su base de datos se elimina por separado. El servidor recibe las solicitudes y sus identificadores; puede estar dentro o fuera del hogar. El token se almacena cifrado con Android Keystore. SolarDream no envía comandos de control. Puedes desconectar la integración y eliminar el token local en Ajustes. Para revocar el token en el servidor usa Home Assistant.

## Eliminación y contacto

Para eliminar preferencias, credenciales locales e historial, borra los datos de Solar Dream en los ajustes de Android o desinstala la aplicación. Contacto: https://jairoserrano.dev/. SolarDream es independiente de los fabricantes y servicios mencionados.
