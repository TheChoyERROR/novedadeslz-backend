# API de Novedades LZ para Amplify Gen 3

El frontend se publica en Amplify Gen 3. El [modelo de integración de AWS con Lambda](https://docs.aws.amazon.com/amplify/latest/userguide/backend-lambda-deploy.html) permite asociar una API a cada entorno de la tienda. La API se despliega con AWS SAM en una pila separada y sigue usando Oracle. El frontend recibe la URL por variables de entorno. Esta configuración no crea una base PostgreSQL.

| Recurso | Función |
| --- | --- |
| `StoreApi` | Spring Boot 4 y Java 21 con [Lambda Web Adapter](https://github.com/aws/aws-lambda-web-adapter). La URL es pública para el catálogo y los pedidos. Spring valida las sesiones de administrador y los tokens de pedido. Spring también aplica CORS. |
| `StockCleanup` | Misma imagen, sin URL pública. Recibe los eventos de [EventBridge Scheduler](https://docs.aws.amazon.com/amplify/latest/userguide/backend-lambda-schedule.html). La programación horaria está desactivada inicialmente. |
| Oracle externo | Las funciones usan el esquema existente. Flyway y la creación de administradores están desactivados en la plantilla. La prueba local usa H2 en memoria. |

El Dockerfile de Render sigue disponible. En el perfil `lambda` se completan las notificaciones de WhatsApp después de confirmar la transacción y antes de finalizar la invocación. Los archivos temporales se escriben en `/tmp`.

## Validación local sin cuenta de AWS

Desde la raíz del backend, con Java 21, Docker con Buildx, AWS SAM CLI y Python 3. Se probó con SAM CLI 1.175.0 en Linux x86_64. Para la última comprobación, usa el binario de [AWS Lambda Runtime Interface Emulator](https://github.com/aws/aws-lambda-runtime-interface-emulator/releases/tag/v1.38) y define `RIE` con su ruta local.

```bash
./mvnw -B -ntp clean package
sam validate --lint --region us-east-1 -t deploy/amplify/template.yaml
sam build --use-buildkit -t deploy/amplify/template.yaml --build-dir .aws-sam/build
sam validate --lint --region us-east-1 -t .aws-sam/build/template.yaml
python3 deploy/amplify/smoke.py --rie "${RIE:?Indica la ruta a aws-lambda-rie}"
```

El emulador usa dos contenedores transitorios, puertos ligados a 127.0.0.1, raíz de solo lectura y datos ficticios. Prueba la API, CORS, login, solicitud de firmas y el evento de limpieza. No envía archivos a Cloudinary. Las pruebas de Spring también verifican la devolución de stock y evitan una segunda liberación al repetir la tarea.

## Requisitos de la vista previa

- Usar una cuenta y una región de AWS con [SSR de Amplify Gen 3](https://docs.aws.amazon.com/amplify/latest/userguide/ssr-supported-features.html), con permisos para Amplify, CloudFormation, SAM, ECR, Lambda, IAM, Scheduler, S3 y la lectura del secreto. Comprobar la [cuota regional de concurrencia](https://docs.aws.amazon.com/lambda/latest/dg/configuration-concurrency.html). La configuración inicial reserva tres ejecuciones para la API y una para la limpieza. Cada entorno de ejecución abre hasta dos conexiones a Oracle. En cuentas con una cuota regional muy baja, `ApiConcurrency=0` omite ambas reservas y las funciones comparten la capacidad de la región. Revisar las sesiones disponibles y establecer reservas cuando aumente la cuota.
- Usar un esquema Oracle de prueba con las [migraciones hasta V7](../../src/main/resources/db/migration) y un administrador de prueba. El frontend de prueba puede crear pedidos y modificar stock. Un nombre de entorno distinto en Amplify no aísla los datos de una API externa.
- Configurar el acceso a Oracle desde AWS. Si Oracle limita las IP, utilizar subredes privadas con salida por NAT con IP fija autorizada en OCI. Pasar `PrivateSubnets` y `SecurityGroup` juntos. La salida debe alcanzar Oracle por el puerto de la cadena JDBC, Secrets Manager y los proveedores HTTPS. La plantilla no crea una VPC ni un NAT.
- Crear en AWS Secrets Manager un secreto JSON del entorno con las claves de la tabla. La plantilla usa referencias dinámicas de CloudFormation para configurar las funciones. Tras rotar un valor, actualizar los recursos afectados para refrescarlo. No guardar valores privados en Git, en el frontend ni en parámetros de comandos.

| Claves del secreto | Cuándo se usan |
| --- | --- |
| `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `JWT_SECRET` | Siempre. URL JDBC de Oracle y clave JWT de al menos 64 bytes. |
| `CLOUDINARY_CLOUD_NAME`, `CLOUDINARY_API_KEY`, `CLOUDINARY_API_SECRET` | Siempre en la API. Usar credenciales de pruebas con permisos de subida y consulta de recursos en la Admin API. |
| `OCR_SPACE_API_KEY` | Al desplegar con `EnableOcr=true`. Con OCR desactivado el comprobante requiere revisión manual. |
| `WHATSAPP_ADMIN_PHONE` y `WHATSAPP_CALLMEBOT_API_KEY` | Para `WhatsAppProvider=callmebot`. |
| `WHATSAPP_ADMIN_PHONE`, `WHATSAPP_CLOUD_API_ACCESS_TOKEN` y `WHATSAPP_CLOUD_API_PHONE_NUMBER_ID` | Para `WhatsAppProvider=meta`. |

## Conexión Oracle con certificado de cliente

Para una base que exige [mTLS con el controlador JDBC Thin](https://docs.oracle.com/en-us/iaas/autonomous-database-serverless/doc/connect-jdbc-thin-wallet.html), usar el descriptor TCPS del servicio de la instancia, puerto 1522 y validación del nombre del servidor. Pasar `OracleWalletArn` con el ARN completo de otro secreto de Secrets Manager en la región de la pila. Las funciones reciben permiso de lectura solo para ese secreto. El JSON contiene `keystore` y `truststore` con los archivos `keystore.jks` y `truststore.jks` en base64, y `password` con la contraseña elegida al descargar el wallet de instancia.

El perfil Lambda recupera el material al inicializar el pool Oracle. Los JKS se escriben bajo `/tmp` con permisos de propietario y solo se configuran en el controlador JDBC. No incluir el ZIP, los JKS ni su contraseña en el contexto Docker, los argumentos de la terminal o el frontend. Mantener desactivadas las trazas de JDBC y Hikari. Al renovar el certificado, actualizar el secreto, renovar los entornos de ejecución de las dos funciones y verificar la conexión antes de retirar el certificado anterior.

Las [reglas de acceso de Oracle](https://docs.oracle.com/en-us/iaas/autonomous-database-serverless/doc/access-control-rules-autonomous.html) también filtran herramientas web. Si se desactiva la lista de IP, exigir primero el certificado de cliente en la base y revisar el acceso a APEX, ORDS y Database Actions. Estos servicios web tienen autenticación propia.

## Publicar una vista previa cuando se autorice

Los comandos de esta sección crean o actualizan recursos y pueden generar cargos. Las rutas parten de `LZ`. Definir primero `AWS_PROFILE`, `AWS_REGION` y `SECRET_NAME`, este último con el nombre del secreto de prueba. Usar AWS CLI v2 con `amplifygen3`. Se verificó la disponibilidad del comando en 2.44.1.

1. Confirmar la cuenta y crear la aplicación una sola vez. Si ya existe, consultar directamente su entorno. Tomar la URL estable de `preview` de [la información del entorno](https://docs.aws.amazon.com/cli/latest/reference/amplifygen3/env/get.html) y asignarla a `APP_ORIGIN` sin barra final. En un entorno nuevo la URL aparece después del primer despliegue. Si el campo `Url` aún muestra `-`, publicar primero el aviso estático desde una carpeta aislada y volver a consultar el entorno. La aplicación usa el nombre configurado en `amplify.jsonc`.

```bash
aws sts get-caller-identity
cd novedades-lz-frontend
aws amplifygen3 create --name novedades-lz-frontend
aws amplifygen3 env get --env preview
```

Desde el frontend, este primer despliegue solo se necesita cuando el entorno aún carece de URL.

```bash
INITIAL_DIR="$(mktemp -d)"
mkdir "$INITIAL_DIR/brand"
cp public/mantenimiento.html "$INITIAL_DIR/index.html"
cp public/brand/logo.png "$INITIAL_DIR/brand/logo.png"
aws amplifygen3 deploy --env preview --prebuilt "$INITIAL_DIR"
APP_ORIGIN="$(aws amplifygen3 env get --env preview --output json | jq -er '.Url | select(startswith("https://"))')"
```

2. Desde el front, ir al backend y desplegar la imagen validada. El ejemplo usa una red existente con salida fija. Definir `PRIVATE_SUBNETS` con los IDs separados por comas y `SECURITY_GROUP` con su grupo de seguridad. Si la conectividad de Oracle está resuelta sin una VPC propia, omitir ambos parámetros. Revisar los cambios antes de aceptarlos.

```bash
cd ../novedadeslz-backend
sam build --use-buildkit -t deploy/amplify/template.yaml --build-dir .aws-sam/build
sam deploy -t .aws-sam/build/template.yaml \
  --stack-name novedadeslz-api-preview --resolve-s3 --resolve-image-repos \
  --capabilities CAPABILITY_IAM --confirm-changeset --no-fail-on-empty-changeset \
  --parameter-overrides "AppOrigin=${APP_ORIGIN:?Falta APP_ORIGIN}" \
    "SecretName=${SECRET_NAME:?Falta SECRET_NAME}" \
    "PrivateSubnets=${PRIVATE_SUBNETS:-}" "SecurityGroup=${SECURITY_GROUP:-}" \
    "OracleWalletArn=${ORACLE_WALLET_ARN:-}" \
    "AdditionalCorsOrigin=${ADDITIONAL_CORS_ORIGIN:-}" \
    EnableCleanup=false WhatsAppProvider=none EnableOcr=false
API_URL="$(aws cloudformation describe-stacks --stack-name novedadeslz-api-preview \
  --query 'Stacks[0].Outputs[?OutputKey==`ApiBaseUrl`].OutputValue | [0]' --output text)"
curl --fail --silent --show-error "${API_URL%/api}/actuator/health"
curl --fail --silent --show-error "$API_URL/products?size=1"
```

3. Confirmar salud `UP` y un listado de prueba válido antes de conectar la web. Publicar desde el código fuente para que Amplify compile con las URLs del entorno. El paquete local de comprobación usa direcciones de loopback y no sirve para publicarlo directamente.

```bash
cd ../novedades-lz-frontend
aws amplifygen3 var set NEXT_PUBLIC_SITE_URL "$APP_ORIGIN" --env preview
aws amplifygen3 var set API_BASE_URL "$API_URL" --env preview
aws amplifygen3 var set NEXT_PUBLIC_API_BASE_URL "$API_URL" --env preview
aws amplifygen3 var set NEXT_PUBLIC_DIRECT_PRODUCT_UPLOADS true --env preview
aws amplifygen3 var set NEXT_PUBLIC_LAMBDA_API true --env preview
aws amplifygen3 deploy --env preview
```

4. Comprobar la URL estable de la tienda, catálogo, ficha, PDF con fotos, login, carga de foto y video, pedido ficticio y comprobante. Si se va a probar WhatsApp, establecer `ApiOrigin` con la salida homónima de la pila, activar el proveedor y usar un destinatario de prueba. Para validar la tarea, usar únicamente la función privada del esquema de prueba.

## Dominio propio

Al conectar un dominio, `AppOrigin` define el origen principal y la base de los enlaces de administración. El parámetro opcional `AdditionalCorsOrigin` admite un segundo origen HTTPS exacto para mantener el acceso desde la dirección de Amplify. No incluir rutas, comodines ni la barra final. La URL de la API se conserva durante el cambio.

1. Registrar ambos nombres en Amplify y añadir el nuevo origen a CORS antes de cambiar el tráfico. Si el dominio raíz solo redirige a `www`, basta con autorizar la dirección final y la dirección anterior de Amplify.
2. Cuando los certificados estén activos, configurar el dominio principal en `AppOrigin` y `NEXT_PUBLIC_SITE_URL`, y pasar la URL anterior en `AdditionalCorsOrigin`. Volver a compilar la tienda para actualizar los enlaces compartidos y los metadatos.
3. Comprobar las cabeceras de CORS de la API con los dos orígenes y con un origen ajeno. Probar además la redirección con una ruta y parámetros, el catálogo, el PDF y el acceso administrativo. Las sesiones y carritos se guardan por origen en el navegador.

## Antes de cambiar producción

- Revisar los valores de Yape, la cuenta de Cloudinary, las credenciales y la cuota de OCR. Las imágenes y videos de productos viajan directamente a Cloudinary y Spring verifica el lote. Una subida interrumpida antes del guardado puede dejar recursos sin asociar. Los comprobantes de más de 4 MiB se optimizan en el navegador por el [límite de invocación de Lambda](https://docs.aws.amazon.com/lambda/latest/dg/gettingstarted-limits.html).
- Medir latencia en frío y generación del PDF con fotos reales. El límite por IP del código es local a cada instancia. Si se requiere un límite global, centralizar el contador antes de ampliar la concurrencia.
- Preparar producción en otra pila con sus propios secretos y el origen de producción. Verificar el estado del esquema, respaldarlo y aplicar por separado solo las migraciones necesarias. Activar `EnableCleanup=true` cuando se haya detenido el proceso anterior para evitar dos programaciones sobre los mismos pedidos.
- Conservar las versiones previas de ambos despliegues. Para revertir, restaurar la web y la imagen Lambda correspondientes, comprobar los orígenes permitidos y mantener una sola tarea de limpieza. La reversión de la aplicación no restaura datos de Oracle.
