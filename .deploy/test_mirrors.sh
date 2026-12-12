#!/bin/bash
for m in docker.m.daocloud.io docker.1ms.run dockerproxy.cn docker.1panel.live hub.rat.dev mirror.ccs.tencentyun.com registry.cn-hangzhou.aliyuncs.com; do
  code=$(timeout 8 curl -s -o /dev/null -w '%{http_code}' "https://$m/v2/" 2>/dev/null)
  echo "$m -> $code"
done
