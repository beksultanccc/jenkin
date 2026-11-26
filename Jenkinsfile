kinsfile
pipeline {
    agent any
    environment {
        IMAGE = "nbeksultan/java-app:${BUILD_NUMBER}"
    }
    stages {
        stage('Build') {
            steps { sh 'docker build -t $IMAGE .' }
        }
        stage('Security Scan') {
            steps { sh 'trivy image --exit-code 1 --severity CRITICAL,HIGH --ignore-unfixed $IMAGE' }
        }
        stage('Push') {
            steps {
                withCredentials([usernamePassword(credentialsId: 'dockerhub',
                        usernameVariable: 'DH_USER', passwordVariable: 'DH_PASS')]) {
                    sh 'echo $DH_PASS | docker login -u $DH_USER --password-stdin'
                    sh 'docker push $IMAGE'
                }
            }
        }
    }
}