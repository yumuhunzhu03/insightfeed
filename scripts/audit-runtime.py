#!/usr/bin/env python3
"""Query OSV for public Maven coordinates from a built Spring Boot JAR.
No source, credentials, paths, or article contents are transmitted.
Report unknown coordinates as well; zero findings is not full security certification.
"""
import io
import json
import re
import sys
import urllib.request
import zipfile

if len(sys.argv) != 2:
    sys.exit("usage: audit-runtime.py executable.jar")
coordinates, unmapped = [], []
explicit = {
    "aspectjweaver": "org.aspectj", "hibernate-core":"org.hibernate.orm",
    "hibernate-commons-annotations":"org.hibernate.common", "hibernate-models":"org.hibernate.models", "jdom2":"org.jdom",
    "mysql-connector-j":"com.mysql", "h2":"com.h2database",
    "jspecify":"org.jspecify", "reactive-streams":"org.reactivestreams",
    "rome":"com.rometools", "rome-utils":"com.rometools",
    "jakarta.inject-api":"jakarta.inject", "jakarta.transaction-api":"jakarta.transaction",
}
prefixes = [
    ("spring-boot-", "org.springframework.boot"), ("spring-data-", "org.springframework.data"),
    ("spring-", "org.springframework"), ("micrometer-", "io.micrometer"),
    ("logback-", "ch.qos.logback"), ("jackson-datatype-", "com.fasterxml.jackson.datatype"),
    ("jackson-module-", "com.fasterxml.jackson.module"), ("jackson-", "com.fasterxml.jackson.core"),
    ("tomcat-embed-", "org.apache.tomcat.embed"),
    ("httpclient5", "org.apache.httpcomponents.client5"), ("httpcore5", "org.apache.httpcomponents.core5"),
]
with zipfile.ZipFile(sys.argv[1]) as boot:
    for n in boot.namelist():
        if not n.startswith("BOOT-INF/lib/") or not n.endswith(".jar"):
            continue
        filename = n.rsplit("/",1)[-1]
        with zipfile.ZipFile(io.BytesIO(boot.read(n))) as jar:
            for path in jar.namelist():
                if not (path.startswith("META-INF/maven/") and path.endswith("/pom.properties")):
                    continue
                props = {}
                for line in jar.read(path).decode(errors="replace").splitlines():
                    if "=" in line and not line.startswith("#"):
                        k,v = line.split("=",1)
                        props[k.strip()] = v.strip()
                if all(k in props for k in ("groupId","artifactId","version")) and filename.startswith(props["artifactId"]+"-"+props["version"]):
                    coordinates.append((props["groupId"]+":"+props["artifactId"],props["version"]))
                    break
            else:
                match = re.match(r"^(.+?)-(\d[^/]+)\.jar$",filename)
                if match:
                    artifact,version=match.groups()
                    group=explicit.get(artifact) or next((g for p,g in prefixes if artifact.startswith(p)),None)
                    # Jackson 3 artifacts can share the filename with Jackson 2.
                    if artifact in ("jackson-core","jackson-databind") and version.startswith("3."):
                        group="tools.jackson.core"
                    if group:
                        coordinates.append((group+":"+artifact,version))
                        continue
                unmapped.append(filename)
coordinates=sorted(set(coordinates))
query={"queries":[{"package":{"ecosystem":"Maven","name":name},"version":ver} for name,ver in coordinates]}
req=urllib.request.Request("https://api.osv.dev/v1/querybatch",data=json.dumps(query).encode(),headers={"Content-Type":"application/json"})
with urllib.request.urlopen(req,timeout=60) as response:
    result=json.load(response)
if len(result.get("results", [])) != len(coordinates):
    sys.exit("OSV response incomplete")
findings=[{"name":name,"version":ver,"advisories":[x["id"] for x in row.get("vulns",[])]}
          for (name,ver),row in zip(coordinates,result["results"]) if row.get("vulns")]
print(json.dumps({"checked":len(coordinates),"unmapped":unmapped,"affected":len(findings),"findings":findings},indent=2))
