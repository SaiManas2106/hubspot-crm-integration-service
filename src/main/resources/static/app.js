const message=document.querySelector('#message');const result=document.querySelector('#result');
async function request(path,method='GET',body){const headers={};if(method!=='GET'){const res=await fetch('/api/csrf');if(!res.ok)throw Error('Sign in to your tenant first');const csrf=await res.json();headers[csrf.header]=csrf.token;headers['Content-Type']='application/json';}const response=await fetch(path,{method,headers,body:body===undefined?undefined:JSON.stringify(body)});if(!response.ok)throw Error('Request failed ('+response.status+'). Check your connection, permissions and input.');return response.status===204?{}:response.json();}
async function run(action){message.textContent='Working…';result.textContent='';try{const data=await action();result.textContent=JSON.stringify(data,null,2);message.textContent='Done';return data;}catch(error){message.textContent=error.message;}}
document.querySelector('#status').onclick=()=>run(()=>request('/api/status'));
document.querySelector('#connect').onclick=()=>run(async()=>{const r=await request('/oauth/start');window.location.assign(r.authorizationUrl);return {status:'Opening HubSpot authorization'};});
document.querySelector('#sync').onclick=()=>run(()=>request('/api/sync','POST'));
document.querySelector('#contacts').onclick=()=>run(()=>request('/api/contacts'));
document.querySelector('#call').onclick=()=>run(()=>request('/api/calls/simulate','POST',{phone:document.querySelector('#phone').value}));
document.querySelector('#update').onclick=()=>run(()=>request('/api/contacts/'+encodeURIComponent(document.querySelector('#contactId').value),'PATCH',{properties:{firstname:document.querySelector('#firstName').value}}));
