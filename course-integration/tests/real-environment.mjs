// Child JVMs inherit OS runtime basics only, never caller Spring/JVM/database/proxy configuration.
export function hostEnvironment(inherited) {
  return Object.fromEntries(Object.entries(inherited).filter(([k])=>/^(PATH|PATHEXT|SYSTEMROOT|WINDIR|COMSPEC|HOME|USERPROFILE|TEMP|TMP|LANG|LC_.+|TZ)$/i.test(k)));
}
export function runtimeEnvironment(inherited,c) {
  const shared={
    server:{address:'127.0.0.1',port:c.port},
    spring:{
      config:{import:''},
      datasource:{url:c.url||'jdbc:invalid:disabled',username:c.dbUser||'',password:c.dbPassword||'',hikari:{'maximum-pool-size':2}},
      jpa:{'open-in-view':false,hibernate:{'ddl-auto':c.kind==='center'?'none':'validate'}},
      data:{redis:{host:'127.0.0.1',port:16379,username:'',password:'',timeout:'2s'}}
    },
    logging:{level:{root:'INFO','com.xmu.rbac3.api':'INFO','com.xmu.rbac3.service':'INFO','com.xmu.rbac3.infrastructure':'INFO','cn.edu.xmu.projectmgt.api':'INFO','cn.edu.xmu.projectmgt.service':'INFO','cn.edu.xmu.projectmgt.infrastructure':'INFO','org.springframework.web.client':'WARN','org.springframework.security':'WARN'}},
    management:{endpoints:{web:{'base-path':'/actuator',exposure:{include:'health'}}}}
  };
  if(c.kind==='center') {
    shared.spring.sql={init:{mode:'always'}};
    shared.spring.data.mongodb={uri:c.mongoUri||'mongodb://127.0.0.1:27017/rbac_logs'};
    shared.management.endpoint={health:{probes:{enabled:true}}};
    shared.app={
      'backend-strategy':c.strategy||'fullpower',
      bootstrap:{enabled:true},
      integration:{'service-key':c.serviceKey||''},
      course:{upstream:c.course||''},
      jwt:{
        issuer:c.issuer||'',
        kid:c.kid||'rbac3-rs256-v1',
        'allow-ephemeral-key':false,
        'private-key-pem':c.privatePem||'',
        'public-key-pem':c.publicPem||''
      }
    };
  }
  if(c.kind==='course') {
    shared.spring.flyway={enabled:true,url:c.url||'jdbc:invalid:disabled',user:c.dbUser||'',password:c.dbPassword||'','clean-disabled':true,locations:['classpath:db/migration']};
    shared.spring.profiles={active:'integration'};
    shared.app={'backend-strategy':c.strategy==='fullpower'?'ddd':(c.strategy||'structured'),identity:{'base-url':c.center},integration:{issuer:c.issuer,'jwk-set-uri':c.center+'/.well-known/jwks.json','service-key':c.serviceKey}};
  }
  return {...hostEnvironment(inherited),JAVA_HOME:c.javaHome,SPRING_APPLICATION_JSON:JSON.stringify(shared)};
}
export function guardDatabase(kind,port,name) {
  if(!['center','course'].includes(kind)||port!==(kind==='center'?13306:13316)||!new RegExp(`^m6_course_real_${kind}_(structured|ddd|fullpower)_[0-9]{13}_[a-f0-9]{8}$`).test(name))throw Error('Unsafe dedicated database refused');
  return '`'+name+'`';
}
