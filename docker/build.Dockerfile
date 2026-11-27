# Build image for "./make.sh --docker": JDK 17 + Zig + Gradle, nothing else.
#
# The Android SDK is deliberately NOT in the image: it is 3-5 GB and its licences
# belong to the host, so make.sh mounts it at /a (the NDK included: $ANDROID_HOME/ndk).
FROM eclipse-temurin:17-jdk-jammy

ARG ZIG_VERSION=0.15.2
ARG GRADLE_VERSION=8.14.3

# The Gradle cache is a named docker volume mounted at /gh; a fresh volume copies the
# ownership of the image directory, so create it as the uid the build runs under.
RUN mkdir -p /gh && chown 1000:1000 /gh

RUN apt-get update \
 && apt-get install -y --no-install-recommends \
      ca-certificates curl unzip xz-utils python3 python3-pip \
 && rm -rf /var/lib/apt/lists/*

# Zig from PyPI: the wheel carries the same official binary, and ziglang.org can crawl
# (0.6 KB/s on one test machine while PyPI gave ~10 MB/s).
RUN pip3 install --no-cache-dir "ziglang==${ZIG_VERSION}" \
 && ZIGBIN="$(find /usr/local/lib/python3* -type f -name zig -perm -u+x | head -1)" \
 && ln -sf "$ZIGBIN" /usr/local/bin/zig \
 && zig version

RUN curl -fsSL -o /tmp/gradle.zip \
      "https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip" \
 && unzip -q /tmp/gradle.zip -d /opt \
 && rm /tmp/gradle.zip \
 && ln -sf "/opt/gradle-${GRADLE_VERSION}/bin/gradle" /usr/local/bin/gradle \
 && gradle --version | sed -n 's/^Gradle \(.*\)/gradle \1/p'

ENV GRADLE_USER_HOME=/gh
WORKDIR /w
