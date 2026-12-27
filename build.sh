#!/bin/bash
# Build ManYaw dengan toolchain lokal di ~/workspace/toolchain.
# Proxy (bila ada di environment) diteruskan ke Gradle tanpa ditulis ke file proyek.
set -e
cd "$(dirname "$0")"
export JAVA_HOME=$HOME/workspace/toolchain/jdk
export ANDROID_HOME=$HOME/workspace/toolchain/android-sdk
export PATH=$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH
# Proxy lokal tanpa auth yang meneruskan ke proxy egress ber-auth (dari env).
if [ -n "$https_proxy" ]; then
  if ! python3 -c "import socket; s=socket.socket(); s.settimeout(1); s.connect(('127.0.0.1',18080)); s.close()" 2>/dev/null; then
    nohup python3 $HOME/workspace/toolchain/local_proxy.py > /tmp/manyaw-proxy.log 2>&1 &
    sleep 1
  fi
  PROXY_ARGS=(-Dhttp.proxyHost=127.0.0.1 -Dhttp.proxyPort=18080 -Dhttps.proxyHost=127.0.0.1 -Dhttps.proxyPort=18080 -Dhttp.nonProxyHosts=localhost -Dhttps.nonProxyHosts=localhost)
else
  PROXY_ARGS=()
fi
export GRADLE_OPTS="--add-opens=java.base/java.util=ALL-UNNAMED --add-opens=java.base/java.lang=ALL-UNNAMED --add-opens=java.base/java.lang.invoke=ALL-UNNAMED --add-opens=java.prefs/java.util.prefs=ALL-UNNAMED --add-exports=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED --add-exports=jdk.compiler/com.sun.tools.javac.util=ALL-UNNAMED --add-opens=java.base/java.nio.charset=ALL-UNNAMED --add-opens=java.base/java.net=ALL-UNNAMED --add-opens=java.base/java.util.concurrent.atomic=ALL-UNNAMED -XX:MaxMetaspaceSize=512m -XX:+HeapDumpOnOutOfMemoryError -Xms256m -Xmx1536m -Dfile.encoding=UTF-8 -Duser.country=US -Duser.language=en -Duser.variant -Djavax.net.ssl.trustStore=$HOME/workspace/toolchain/truststore.jks -Djavax.net.ssl.trustStorePassword=changeit"
exec $HOME/workspace/toolchain/gradle-8.9/bin/gradle --no-daemon "${PROXY_ARGS[@]}" "$@"
