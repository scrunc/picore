"""Compile and exercise the examples using locally installed dependencies."""
import argparse, os, subprocess
from pathlib import Path

root=Path(__file__).resolve().parents[1]
build=root/'build'
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--classpath',help='PiCore, Paper and dependency classpath. Defaults to workspace libraries.')
args=parser.parse_args()
classes=build/'classes'
classes.mkdir(exist_ok=True,parents=True)
server=root.parents[3]/'local-deploys'/'pixeledge_studio'
default=[root.parents[1]/'source/target/PiCore.jar',server/'plugins/PiCore.jar',*sorted((server/'libraries').rglob('*.jar'))]
deps=args.classpath or os.pathsep.join(x.resolve().as_posix() for x in default if x.is_file())
if not deps:parser.error('Supply --classpath for PiCore, Paper and their dependencies.')
names=['RewardMenu','KitCases','KitShowcase','PortalHub','PortalRoutes']
sources=[build/n/'java/arcade'/(n+'.java') for n in names]
if not all(f.exists() for f in sources):parser.error('Run python scripts/check.py first.')
cp=os.pathsep.join([classes.as_posix(),deps,*[(build/n/'resources').as_posix() for n in names]])
argfile=build/'test.args'
argfile.write_text('-classpath "'+cp.replace(chr(92),'/')+'"',encoding='utf8')
subprocess.run(['javac','-proc:none','@'+str(argfile),'-d',classes,*sources,root/'scripts/Check.java',
                root/'references/RewardsExample.java'],check=True)
subprocess.run(['java','-ea','@'+str(argfile),'Check'],check=True)

