const fs=require("fs"),crypto=require("crypto"),exec=require("child_process").execFileSync
const sha=f=>crypto.createHash("sha256").update(fs.readFileSync(f)).digest("hex")
const dpkg=exec("dpkg-query",["-W","-f=${Package}\t${Version}\t${Architecture}\t${db:Status-Abbrev}\n"],{encoding:"utf8"}).trimEnd().split("\n").map(l=>l.split("\t")).filter(r=>r[3].startsWith("ii")).map(r=>r.slice(0,3))
const packages=[], jars={}
function scan(dir){
 for(const d of fs.readdirSync(dir,{withFileTypes:true})){
 const p=dir+"/"+d.name
 if(d.isDirectory())scan(p)
 if(d.isFile()&&d.name==="package.json"){
 const {name,version,license}=JSON.parse(fs.readFileSync(p))
 if(name&&version)packages.push([name,version,typeof license==="string"?license:null,p])
 }
 }}
for(const path of ["/app/node_modules","/usr/local/lib/node_modules","/opt"])if(fs.existsSync(path)) scan(path)
if(fs.existsSync("/opt/verifier/lib"))for(const f of fs.readdirSync("/opt/verifier/lib"))jars[f]=sha("/opt/verifier/lib/"+f)
const copyrights={}
for (const [name] of dpkg) {
 const file="/usr/share/doc/"+name+"/copyright"
 if(fs.existsSync(file))copyrights[name]=[...new Set([...fs.readFileSync(file,"utf8").matchAll(/^License: (.{1,85})$/gm)].map(m=>m[1]))]
}
console.log(JSON.stringify({copyrights,lock:sha("/app/package-lock.json"),node:process.version,sha:sha(process.execPath),dpkg,packages,jars,jre:fs.existsSync("/opt/java/openjdk/release")?fs.readFileSync("/opt/java/openjdk/release","utf8").match(/^JAVA_RUNTIME_VERSION="([^"]+)"/m)[1]:null}))
