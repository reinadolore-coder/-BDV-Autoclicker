# BDV Autoclicker

Aplicación Android de asistencia para el flujo de compra de divisas del Banco de Venezuela.

## Estado
Base inicial del proyecto. La primera versión ofrece una guía manual con botón de inicio y controles visibles. No realiza operaciones bancarias automáticamente.

## Alcance seguro
- No solicita, captura ni almacena usuario, contraseña, PIN, códigos OTP ni datos de tarjetas.
- No pulsa botones de confirmar, comprar, aceptar o enviar.
- La persona usuaria revisa los datos y realiza manualmente cualquier operación financiera.
- No intenta evadir CAPTCHA, autenticación, límites ni controles del banco.

## Abrir
Abre esta carpeta en Android Studio y sincroniza Gradle. Requiere Android SDK 35 y JDK 17.

## Próximos pasos
Definir los campos de la guía a partir del flujo de referencia y probar la interfaz en un dispositivo Android.

Build workflow: release signing validates the configured keystore and uses a temporary CI key only as a fallback. A fallback-signed APK is installable but cannot receive updates signed with a different key.
